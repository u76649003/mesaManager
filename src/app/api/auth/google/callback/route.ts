import { NextResponse } from 'next/server';
import { createClient } from '@/lib/supabase/server';
import { createAdminClient } from '@/lib/supabase/admin';
import { googleRedirectUri, siteOrigin } from '@/lib/siteUrl';

// Error con texto ya apto para el usuario; cualquier otro se sustituye por uno genérico.
class UserFacingError extends Error {}

export async function GET(request: Request) {
  const { searchParams } = new URL(request.url);
  const code = searchParams.get('code');
  const tenantId = searchParams.get('state'); // The state contains the tenantId passed earlier
  
  // H5: nunca el origen de la petición (en producción puede llegar como localhost); la base
  // configurada, la misma que usa el inicio del flujo para el redirect_uri.
  const origin = siteOrigin(request.url);

  if (!code || !tenantId) {
    return NextResponse.redirect(`${origin}/dashboard/settings?google_error=${encodeURIComponent('Google no devolvió la autorización. Vuelve a conectar la cuenta.')}`);
  }
  
  const clientId = process.env.GOOGLE_CLIENT_ID;
  const clientSecret = process.env.GOOGLE_CLIENT_SECRET;
  
  if (!clientId || !clientSecret) {
    return NextResponse.redirect(`${origin}/dashboard/settings?google_error=Credenciales+de+Google+no+configuradas+en+el+servidor`);
  }
  
  const redirectUri = googleRedirectUri(request.url);
  
  try {
    // 1. Exchange auth code for access & refresh tokens
    const response = await fetch('https://oauth2.googleapis.com/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        code,
        client_id: clientId,
        client_secret: clientSecret,
        redirect_uri: redirectUri,
        grant_type: 'authorization_code',
      }),
    });
    
    const tokenData = await response.json();
    
    if (tokenData.error) {
      console.error('Google token exchange failed:', tokenData.error, tokenData.error_description);
      throw new UserFacingError('Google no aceptó la autorización. Vuelve a conectar la cuenta.');
    }
    
    // 2. Fetch the connected Google Account email
    const userResponse = await fetch('https://www.googleapis.com/oauth2/v2/userinfo', {
      headers: { Authorization: `Bearer ${tokenData.access_token}` },
    });
    const userData = await userResponse.json();
    const email = userData.email;
    
    if (!email) {
      throw new UserFacingError('No se pudo recuperar la dirección de correo electrónico de Google.');
    }
    
    // 3. Solo owner/manager activo de ESTE restaurante (el state lo controla el navegador).
    // authenticated ya no escribe directo en tenants (20261230040000), y los tokens nunca
    // pasan por el cliente: se guardan aquí con service_role tras comprobar el restaurante.
    const supabase = await createClient();
    const { data: { user } } = await supabase.auth.getUser();
    if (!user) {
      throw new UserFacingError('Sesión no válida. Vuelve a iniciar sesión.');
    }
    const { data: profile } = await supabase
      .from('user_profiles')
      .select('tenant_id, role, is_active')
      .eq('id', user.id)
      .single();
    if (!profile || !profile.is_active || profile.tenant_id !== tenantId
        || !['owner', 'manager'].includes(profile.role)) {
      throw new UserFacingError('No tienes permiso para conectar Google en este restaurante. Solo el propietario o un encargado pueden hacerlo.');
    }

    // 4. Update the tenant record with the secure OAuth credentials
    const { error } = await createAdminClient()
      .from('tenants')
      .update({
        google_access_token: tokenData.access_token,
        google_refresh_token: tokenData.refresh_token || null, // refresh token is sent on first prompt consent
        google_token_expiry: new Date(Date.now() + tokenData.expires_in * 1000).toISOString(),
        google_email: email,
        smtp_host: 'smtp.gmail.com', // Pre-fill SMTP indicator fields
        smtp_port: 587,
        smtp_user: email,
        smtp_from: `"MesaManager" <${email}>`,
      })
      .eq('id', tenantId);
      
    if (error) {
      console.error('Error saving Google tokens:', error);
      throw new UserFacingError('No se pudo guardar la conexión con Google. Vuelve a intentarlo.');
    }
    
    // Redirect back to general settings page with a success query parameter
    return NextResponse.redirect(`${origin}/dashboard/settings?google_success=true`);
  } catch (err: any) {
    console.error('Error in Google OAuth Callback:', err);
    const message = err instanceof UserFacingError
      ? err.message
      : 'No se pudo conectar con Google. Revisa la conexión y vuelve a intentarlo.';
    return NextResponse.redirect(`${origin}/dashboard/settings?google_error=${encodeURIComponent(message)}`);
  }
}
