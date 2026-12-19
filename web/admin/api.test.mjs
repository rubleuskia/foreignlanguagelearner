import assert from 'node:assert/strict';
import {test} from 'node:test';
import {AdminApi, AdminApiError, connect, localToken} from './api.mjs';

function browser(href) {
  const data = new Map();
  const url = new URL(href);
  const location = {origin: url.origin, href, pathname: url.pathname, search: url.search, hash: url.hash, assign(value) { this.assigned = value; }};
  const history = {replaceState(_state, _title, path) { this.path = path; }};
  const storage = {setItem: (key, value) => data.set(key, value), getItem: key => data.get(key) ?? null, removeItem: key => data.delete(key)};
  return {location, history, storage, data};
}

const json = (status, body) => ({ok: status < 400, status, text: async () => JSON.stringify(body), json: async () => body});

test('local token moves from the fragment into session storage', () => {
  const {location, history, storage, data} = browser('http://127.0.0.1:8774/admin/exams/x?rev=1#token=secret');
  assert.equal(localToken({location, history, storage}), 'secret');
  assert.equal(history.path, '/admin/exams/x?rev=1');
  assert.equal(data.get('exam-admin-token'), 'secret');
});

test('api sends bearer token and JSON, and reports error codes', async () => {
  const calls = [];
  const api = new AdminApi({base: 'https://api.example/', token: async () => 't', fetchImpl: async (url, init) => {
    calls.push({url: url.href, ...init});
    return url.pathname.endsWith('/drafts/d') ? json(409, {error: {code: 'DRAFT_VERSION_CONFLICT'}}) : json(200, {ok: true});
  }});
  assert.deepEqual(await api.createNote('exam 1', {text: 'x'}), {ok: true});
  assert.equal(calls[0].url, 'https://api.example/v1/admin/exams/exam%201/notes');
  assert.equal(calls[0].headers.Authorization, 'Bearer t');
  assert.equal(calls[0].body, '{"text":"x"}');
  const error = await api.updateDraft('e', 'd', 2, []).catch(value => value);
  assert.ok(error instanceof AdminApiError);
  assert.equal(error.code, 'DRAFT_VERSION_CONFLICT');
  assert.equal(JSON.parse(calls[1].body).expected_version, 2);
  await assert.rejects(api.request('GET', '/v1/exams'), /Admin API path/);
  assert.equal(api.asset('e', 'r', 'evidence/paper/page-001.png').constructor, Promise);
});

test('local mode without config uses the host token', async () => {
  const {location, history, storage} = browser('http://127.0.0.1:8774/admin/#token=abc');
  const session = await connect({location, history, storage, fetchImpl: async url => url.pathname === '/admin/config.json' ? json(404, {}) : json(200, {admin: true, user: 'local-pilot'})});
  assert.equal(session.mode, 'local');
  assert.equal(session.user, 'local-pilot');
  const empty = browser('http://127.0.0.1:8774/admin/');
  await assert.rejects(connect({...empty, fetchImpl: async () => json(404, {})}), error => error.code === 'LOCAL_TOKEN_REQUIRED');
});

test('cloud mode remembers the page, signs in and reports missing admin group', async () => {
  const {location, history, storage, data} = browser('https://exams.example/admin/exams/x');
  let signedIn = false;
  class ExamAuth { async completeCallback() { return signedIn; } async signIn() { this.started = true; } accessToken() { return 'token'; } }
  const fetchImpl = async url => url.pathname === '/admin/config.json'
    ? json(200, {cognitoDomain: 'https://auth.example', clientId: 'c', redirectUri: 'https://exams.example/admin/', apiBase: 'https://api.example/'})
    : json(403, {error: {code: 'EXAM_ADMIN_REQUIRED'}});
  assert.deepEqual(await connect({location, history, storage, fetchImpl, importAuth: async () => ({ExamAuth})}), {redirecting: true});
  assert.equal(data.get('exam-admin-return'), '/admin/exams/x');
  signedIn = true;
  await assert.rejects(connect({location, history, storage, fetchImpl, importAuth: async () => ({ExamAuth})}), error => error.code === 'EXAM_ADMIN_REQUIRED');
  assert.equal(history.path, '/admin/exams/x');
});
