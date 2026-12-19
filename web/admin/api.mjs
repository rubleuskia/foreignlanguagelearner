// Admin API client and sign-in. Locally the page receives the host token in the URL fragment
// (`/admin/#token=…`) and keeps it in sessionStorage; in AWS it signs in with the site's Cognito
// client (PKCE, `/auth.mjs` of the student site) and the API checks the exam-admins group.

const tokenKey = 'exam-admin-token';
const returnKey = 'exam-admin-return';

export class AdminApiError extends Error {
  constructor(status, code, details) {
    super(code ? `${code} (HTTP ${status})` : `HTTP ${status}`);
    this.status = status;
    this.code = code;
    this.details = details ?? null;
  }
}

export class AdminApi {
  constructor({base, token, fetchImpl = globalThis.fetch.bind(globalThis)}) {
    this.base = new URL(base);
    this.token = token;
    this.fetch = fetchImpl;
  }

  async request(method, path, body) {
    if (!path.startsWith('/v1/admin')) throw new Error('Admin API path expected');
    const headers = {Authorization: `Bearer ${await this.token()}`};
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const response = await this.fetch(new URL(path, this.base), {method, headers, cache: 'no-store', credentials: 'omit',
      body: body === undefined ? undefined : JSON.stringify(body)});
    const text = await response.text();
    let json = null;
    try { json = text ? JSON.parse(text) : null; } catch { json = null; }
    if (!response.ok) throw new AdminApiError(response.status, json?.error?.code, json?.error?.details);
    return json;
  }

  exam(id) { return `/v1/admin/exams/${encodeURIComponent(id)}`; }
  revision(id, revision) { return `${this.exam(id)}/revisions/${encodeURIComponent(revision)}`; }

  session() { return this.request('GET', '/v1/admin/session'); }
  flags() { return this.request('GET', '/v1/admin/flags'); }
  index(query = '') { return this.request('GET', `/v1/admin/exams${query ? `?${query}` : ''}`); }
  entry(id) { return this.request('GET', this.exam(id)); }
  package(id, revision) { return this.request('GET', this.revision(id, revision)); }
  student(id, revision) { return this.request('GET', `${this.revision(id, revision)}/student`); }
  asset(id, revision, path) { return this.request('GET', `${this.revision(id, revision)}/assets?path=${encodeURIComponent(path)}`); }
  exportPackage(id, revision) { return this.request('GET', `${this.revision(id, revision)}/export`); }
  notes(id) { return this.request('GET', `${this.exam(id)}/notes`); }
  createNote(id, note) { return this.request('POST', `${this.exam(id)}/notes`, note); }
  updateNote(id, noteId, change) { return this.request('PATCH', `${this.exam(id)}/notes/${encodeURIComponent(noteId)}`, change); }
  pin(id, revision) { return this.request('PUT', `${this.exam(id)}/canonical`, {revision}); }
  unpin(id) { return this.request('DELETE', `${this.exam(id)}/canonical`); }
  drafts(id) { return this.request('GET', `${this.exam(id)}/drafts`); }
  createDraft(id, baseRevision) { return this.request('POST', `${this.exam(id)}/drafts`, {base_revision: baseRevision}); }
  draft(id, draftId) { return this.request('GET', `${this.exam(id)}/drafts/${encodeURIComponent(draftId)}`); }
  updateDraft(id, draftId, expectedVersion, operations) {
    return this.request('PUT', `${this.exam(id)}/drafts/${encodeURIComponent(draftId)}`, {expected_version: expectedVersion, operations});
  }
  discardDraft(id, draftId) { return this.request('DELETE', `${this.exam(id)}/drafts/${encodeURIComponent(draftId)}`); }
  publish(id, draftId, commit = {}) { return this.request('POST', `${this.exam(id)}/drafts/${encodeURIComponent(draftId)}/publish`, commit); }
  audit(id) { return this.request('GET', `${this.exam(id)}/audit`); }
}

/** Takes `#token=…` out of the address (and history) into sessionStorage. */
export function localToken({location, history, storage}) {
  const fragment = new URLSearchParams(location.hash.replace(/^#/, ''));
  const token = fragment.get('token');
  if (token) {
    storage.setItem(tokenKey, token);
    history.replaceState(null, '', location.pathname + location.search);
  }
  return storage.getItem(tokenKey);
}

/**
 * Starts a session. Returns {api, mode, signOut} or {redirecting: true} while Cognito sign-in runs.
 * Throws AdminApiError 403 EXAM_ADMIN_REQUIRED for signed-in users outside the admin group.
 */
export async function connect({location = globalThis.location, history = globalThis.history, storage = globalThis.sessionStorage,
                               fetchImpl = globalThis.fetch.bind(globalThis), importAuth = () => import('/auth.mjs')} = {}) {
  const configResponse = await fetchImpl(new URL('/admin/config.json', location.origin), {cache: 'no-store'});
  if (!configResponse.ok) {
    const token = localToken({location, history, storage});
    if (!token) throw new AdminApiError(401, 'LOCAL_TOKEN_REQUIRED');
    const api = new AdminApi({base: location.origin, token: async () => token, fetchImpl});
    return {api, mode: 'local', user: (await api.session()).user, signOut: () => storage.removeItem(tokenKey)};
  }
  const config = await configResponse.json();
  const {ExamAuth} = await importAuth();
  const auth = new ExamAuth({domain: config.cognitoDomain, clientId: config.clientId, redirectUri: config.redirectUri, storage, fetchImpl, location, history});
  if (!await auth.completeCallback()) {
    storage.setItem(returnKey, location.pathname + location.search);
    await auth.signIn();
    return {redirecting: true};
  }
  const target = storage.getItem(returnKey);
  storage.removeItem(returnKey);
  if (target?.startsWith('/admin/')) history.replaceState(null, '', target);
  const api = new AdminApi({base: config.apiBase, token: async () => auth.accessToken(), fetchImpl});
  return {api, mode: 'cloud', user: (await api.session()).user, signOut: () => auth.signOut()};
}
