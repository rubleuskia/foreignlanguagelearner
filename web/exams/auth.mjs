const key = 'exam-oauth-pkce';
const base64url = bytes => btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');

/** Cognito hosted login using authorization code + PKCE; tokens stay in memory. */
export class ExamAuth {
  constructor({domain, clientId, redirectUri, cryptoImpl = globalThis.crypto, storage = globalThis.sessionStorage,
               fetchImpl = globalThis.fetch, location = globalThis.location, history = globalThis.history, now = Date.now}) {
    this.domain = new URL(domain);
    this.redirect = new URL(redirectUri);
    if (this.domain.protocol !== 'https:' || this.domain.username || this.domain.password || this.domain.search || this.domain.hash || this.domain.pathname !== '/')
      throw new Error('Invalid sign-in domain');
    if (this.redirect.origin !== location.origin || this.redirect.hash || this.redirect.search || !clientId) throw new Error('Invalid sign-in configuration');
    this.clientId = clientId;
    this.crypto = cryptoImpl;
    this.storage = storage;
    this.fetch = fetchImpl;
    this.location = location;
    this.history = history;
    this.now = now;
    this.token = null;
    this.expiresAt = 0;
    this.owner = null;
  }

  async signIn() {
    const verifier = base64url(this.crypto.getRandomValues(new Uint8Array(32)));
    const state = base64url(this.crypto.getRandomValues(new Uint8Array(32)));
    const challenge = base64url(new Uint8Array(await this.crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier))));
    this.storage.setItem(key, JSON.stringify({state, verifier, createdAt: this.now()}));
    const authorize = new URL('/oauth2/authorize', this.domain);
    authorize.search = new URLSearchParams({response_type: 'code', client_id: this.clientId, redirect_uri: this.redirect.href,
      scope: 'openid email', state, code_challenge_method: 'S256', code_challenge: challenge}).toString();
    this.location.assign(authorize.href);
  }

  async completeCallback() {
    const current = new URL(this.location.href);
    if (!current.searchParams.has('code') && !current.searchParams.has('error')) return false;
    // Remove authorization data from browser history, including on failure.
    this.history.replaceState(null, '', this.redirect.pathname);
    const raw = this.storage.getItem(key);
    this.storage.removeItem(key);
    let pending;
    try { pending = JSON.parse(raw); } catch { throw new Error('Sign-in session is invalid'); }
    if (!pending || typeof pending.state !== 'string' || typeof pending.verifier !== 'string' ||
        current.searchParams.get('state') !== pending.state || this.now() - pending.createdAt > 600000 || this.now() < pending.createdAt)
      throw new Error('Sign-in session expired or did not match');
    if (current.searchParams.has('error')) throw new Error('Sign-in was not completed');
    const code = current.searchParams.get('code');
    if (!code) throw new Error('Sign-in code is missing');
    const response = await this.fetch(new URL('/oauth2/token', this.domain), {method: 'POST', credentials: 'omit', cache: 'no-store',
      headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: new URLSearchParams({grant_type: 'authorization_code',
        client_id: this.clientId, code, redirect_uri: this.redirect.href, code_verifier: pending.verifier})});
    if (!response.ok) throw new Error('Sign-in could not be completed');
    const result = await response.json();
    if (typeof result.access_token !== 'string' || result.token_type?.toLowerCase() !== 'bearer' ||
        !Number.isFinite(result.expires_in) || result.expires_in <= 0) throw new Error('Invalid sign-in response');
    let claims;
    try {
      const payload = result.access_token.split('.')[1];
      const binary = atob(payload.replace(/-/g, '+').replace(/_/g, '/'));
      claims = JSON.parse(new TextDecoder().decode(Uint8Array.from(binary, char => char.charCodeAt(0))));
    } catch { throw new Error('Invalid sign-in token'); }
    if (typeof claims.sub !== 'string' || !claims.sub) throw new Error('Sign-in token has no user identity');
    this.token = result.access_token;
    this.expiresAt = this.now() + result.expires_in * 1000;
    // Used only to partition local drafts. The API validates the token itself.
    this.owner = claims.sub;
    return true;
  }

  accessToken() {
    if (!this.token || this.now() >= this.expiresAt - 30000) throw new Error('Sign in to continue');
    return this.token;
  }

  clear() { this.token = null; this.owner = null; this.expiresAt = 0; this.storage.removeItem(key); }

  signOut() {
    this.clear();
    const url = new URL('/logout', this.domain);
    url.search = new URLSearchParams({client_id: this.clientId, logout_uri: this.redirect.href}).toString();
    this.location.assign(url.href);
  }
}
