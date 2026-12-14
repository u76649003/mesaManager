import { type NextRequest, NextResponse } from 'next/server';

function cleanTextForSpeech(input: string): string {
  return input
    .replace(/[*#_~`>[\]()]/g, ' ')
    .replace(/€/g, ' euros ')
    .replace(/&/g, ' y ')
    .replace(/%/g, ' por ciento ')
    .replace(/[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}]/gu, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function splitIntoSpeechChunks(text: string, maxChunkLen = 140): string[] {
  if (text.length <= maxChunkLen) return [text];

  const sentences = text.match(/[^.!?;\n]+[.!?;\n]*/g) || [text];
  const chunks: string[] = [];
  let current = '';

  for (const sentence of sentences) {
    const trimmed = sentence.trim();
    if (!trimmed) continue;

    if (current.length + trimmed.length + 1 <= maxChunkLen) {
      current = current ? `${current} ${trimmed}` : trimmed;
    } else {
      if (current) chunks.push(current);
      if (trimmed.length <= maxChunkLen) {
        current = trimmed;
      } else {
        const parts = trimmed.split(/([,:]\s*)/);
        let sub = '';
        for (const part of parts) {
          if (sub.length + part.length <= maxChunkLen) {
            sub += part;
          } else {
            if (sub.trim()) chunks.push(sub.trim());
            sub = part;
          }
        }
        current = sub.trim();
      }
    }
  }

  if (current.trim()) chunks.push(current.trim());
  return chunks.length ? chunks : [text.slice(0, maxChunkLen)];
}

// ── OpenAI TTS (best quality, requires OPENAI_API_KEY) ────────
async function fetchOpenAIAudio(text: string, apiKey: string): Promise<Buffer | null> {
  try {
    const response = await fetch('https://api.openai.com/v1/audio/speech', {
      method: 'POST',
      headers: {
        'Authorization': `Bearer ${apiKey}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({
        model: 'tts-1',
        input: text,
        voice: 'nova',   // natural, warm female voice
        speed: 1.0,
        response_format: 'mp3',
      }),
    });

    if (response.ok) {
      const buf = Buffer.from(await response.arrayBuffer());
      if (buf.byteLength > 100) return buf;
    }
  } catch (err) {
    console.warn('[TTS] OpenAI TTS failed:', err);
  }
  return null;
}

// ── Microsoft Edge Neural TTS (es-ES-ElviraNeural) ────────────
async function fetchEdgeNeuralAudio(chunk: string): Promise<Buffer | null> {
  try {
    const escaped = chunk.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
    const ssml = `<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='es-ES'>
      <voice name='es-ES-ElviraNeural'>
        <prosody rate='-2%' pitch='+1%'>${escaped}</prosody>
      </voice>
    </speak>`;

    const response = await fetch(
      'https://speech.platform.bing.com/consumer/speech/synthesize/readaloud/single-execution/content?trustedclienttoken=6A5AA1D4EA594E74A77F3D0794F08C45',
      {
        method: 'POST',
        headers: {
          'Content-Type': 'application/ssml+xml',
          'X-RequestId': Math.random().toString(36).substring(2, 15),
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0',
        },
        body: ssml,
        signal: AbortSignal.timeout(5000),
      }
    );

    if (response.ok) {
      const buf = Buffer.from(await response.arrayBuffer());
      if (buf.byteLength > 100) return buf;
    }
  } catch (err) {
    console.warn('[TTS] Edge Neural TTS failed:', err);
  }
  return null;
}

// ── Google Translate TTS (last resort) ────────────────────────
async function fetchGoogleAudio(chunk: string): Promise<Buffer> {
  const url = `https://translate.google.com/translate_tts?ie=UTF-8&q=${encodeURIComponent(chunk)}&tl=es&client=tw-ob`;
  const response = await fetch(url, {
    headers: {
      'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36',
      'Referer': 'https://translate.google.com/',
    },
    next: { revalidate: 86400 },
  });

  if (!response.ok) throw new Error(`Google TTS ${response.status}`);
  return Buffer.from(await response.arrayBuffer());
}

export async function GET(req: NextRequest): Promise<NextResponse> {
  const textParam = req.nextUrl.searchParams.get('text');
  if (!textParam?.trim()) {
    return NextResponse.json({ error: 'Text parameter is required' }, { status: 400 });
  }

  const cleaned = cleanTextForSpeech(textParam);
  if (!cleaned) {
    return NextResponse.json({ error: 'No readable speech text' }, { status: 400 });
  }

  const openaiKey = process.env.OPENAI_API_KEY || null;

  try {
    let combined: Buffer;

    if (openaiKey) {
      // OpenAI TTS: single call for the full text (no need to chunk)
      const buf = await fetchOpenAIAudio(cleaned, openaiKey);
      if (buf) {
        combined = buf;
      } else {
        // Fallback to Edge Neural per chunk
        const chunks = splitIntoSpeechChunks(cleaned);
        const buffers = await Promise.all(chunks.map(async (c) => {
          const b = await fetchEdgeNeuralAudio(c);
          return b ?? await fetchGoogleAudio(c);
        }));
        combined = Buffer.concat(buffers);
      }
    } else {
      // No OpenAI key: Edge Neural → Google Translate
      const chunks = splitIntoSpeechChunks(cleaned);
      const buffers = await Promise.all(chunks.map(async (c) => {
        const b = await fetchEdgeNeuralAudio(c);
        return b ?? await fetchGoogleAudio(c);
      }));
      combined = Buffer.concat(buffers);
    }

    return new NextResponse(combined.buffer as ArrayBuffer, {
      status: 200,
      headers: {
        'Content-Type': 'audio/mpeg',
        'Content-Length': String(combined.length),
        'Cache-Control': 'public, max-age=86400, stale-while-revalidate=604800',
      },
    });
  } catch (error) {
    console.error('[TTS-API] Error generating speech:', error);
    return NextResponse.json({ error: 'Failed to synthesize speech' }, { status: 500 });
  }
}
