'use server';
// ============================================================
// MesaManager — /api/assistant/chat  (Gemini only)
// ============================================================

import { type NextRequest, NextResponse } from 'next/server';
import type { AIMessage, AITool, AIToolCall } from '@/lib/assistant/ai/types';
import { createClient } from '@/lib/supabase/server';
import { readTenantSecrets } from '@/lib/supabase/tenantSecrets';

const GEMINI_MODEL = process.env.GEMINI_MODEL || 'gemini-2.0-flash';

// ── Active request map (concurrency guard per session) ────────
const pendingRequests = new Map<string, AbortController>();

interface ChatRequest {
  messages: AIMessage[];
  tools: AITool[];
  restaurantContext: string;
  sessionId?: string;
}

export async function POST(req: NextRequest): Promise<NextResponse> {
  // ── Resolve Gemini API key (tenant override > env) ────────
  let geminiKey: string | null = null;
  try {
    const supabase = await createClient();
    const { data: { user } } = await supabase.auth.getUser();
    if (user) {
      const { data: profile } = await supabase
        .from('user_profiles')
        .select('tenant_id')
        .eq('id', user.id)
        .single();
      if (profile?.tenant_id) {
        // H2: la clave solo se lee en servidor con service_role, tras comprobar el restaurante.
        const tenant = await readTenantSecrets(profile.tenant_id, ['gemini_api_key'] as const);
        if (typeof tenant?.gemini_api_key === 'string' && tenant.gemini_api_key) geminiKey = tenant.gemini_api_key;
      }
    }
  } catch (err) {
    console.warn('[AI-API] Failed to retrieve tenant Gemini key:', err);
  }

  geminiKey = geminiKey || process.env.GEMINI_API_KEY || null;

  if (!geminiKey) {
    return NextResponse.json({ available: false, error: 'No Gemini API key configured' });
  }

  let body: ChatRequest;
  try {
    body = await req.json() as ChatRequest;
  } catch {
    return NextResponse.json({ available: false, error: 'Invalid request body' }, { status: 400 });
  }

  const { messages, tools, sessionId } = body;

  if (!messages || !Array.isArray(messages)) {
    return NextResponse.json({ available: false, error: 'messages required' }, { status: 400 });
  }

  // ── Abort any in-flight request for this session ──────────
  const sid = sessionId ?? 'default';
  pendingRequests.get(sid)?.abort();
  const controller = new AbortController();
  pendingRequests.set(sid, controller);
  const timeout = setTimeout(() => controller.abort(), 10000);

  try {
    console.info(`[AI-API] → Gemini ${GEMINI_MODEL} (${messages.length} messages)`);

    const response = await fetch(
      'https://generativelanguage.googleapis.com/v1beta/openai/chat/completions',
      {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Authorization': `Bearer ${geminiKey}`,
        },
        body: JSON.stringify({
          model: GEMINI_MODEL,
          messages,
          tools: tools?.length ? tools : undefined,
          temperature: 0.4,
        }),
        signal: controller.signal,
      }
    );

    if (!response.ok) {
      const errorText = await response.text();
      console.warn(`[AI-API] Gemini ${response.status}: ${errorText}`);
      return NextResponse.json({ available: false, error: `Gemini HTTP ${response.status}` });
    }

    const data = await response.json();
    const message = data.choices?.[0]?.message;

    if (!message) {
      return NextResponse.json({ available: false, error: 'Empty response from Gemini' });
    }

    const toolCalls: AIToolCall[] | undefined = message.tool_calls?.map((tc: any, i: number) => ({
      id: tc.id || `call_${i}_${Date.now()}`,
      type: 'function' as const,
      function: {
        name: tc.function.name,
        arguments: typeof tc.function.arguments === 'string'
          ? tc.function.arguments
          : JSON.stringify(tc.function.arguments),
      },
    }));

    const finishReason = toolCalls?.length ? 'tool_calls' : (data.choices?.[0]?.finish_reason || 'stop');
    console.info(`[AI-API] ← finish_reason=${finishReason} tool_calls=${toolCalls?.length ?? 0}`);

    return NextResponse.json({
      available: true,
      content: message.content ?? null,
      tool_calls: toolCalls,
      finish_reason: finishReason,
    });

  } catch (err: unknown) {
    if (err instanceof Error && err.name === 'AbortError') {
      return NextResponse.json({ available: false, error: 'timeout' });
    }
    const msg = err instanceof Error ? err.message : String(err);
    console.warn('[AI-API] Error:', msg);
    return NextResponse.json({ available: false, error: msg });
  } finally {
    clearTimeout(timeout);
    if (pendingRequests.get(sid) === controller) pendingRequests.delete(sid);
  }
}
