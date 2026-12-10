import assert from 'node:assert/strict';
import {test} from 'node:test';
import {webcrypto} from 'node:crypto';
import {ExamAuth} from './auth.mjs';

function fixture(fetchImpl) {
  const data = new Map();
  const storage = {setItem: (key, value) => data.set(key, value), getItem: key => data.get(key) ?? null, removeItem: key => data.delete(key)};
  const location = {origin: 'https://exam.example', href: 'https://exam.example/', assign(value) { this.destination = value; }};
  const history = {replaceState(_state, _title, path) { this.path = path; }};
  const auth = new ExamAuth({domain: 'https://auth.example', clientId: 'client', redirectUri: 'https://exam.example/',
    cryptoImpl: webcrypto, storage, fetchImpl, location, history, now: () => 1000});
  return {auth, data, location, history};
}

test('uses PKCE, validates callback state, and keeps token out of storage', async () => {
  const token = `x.${Buffer.from(JSON.stringify({sub: 'user-id'})).toString('base64url')}.x`;
  let tokenRequest;
  const {auth, data, location, history} = fixture(async (url, request) => {
    tokenRequest = {url: url.href, ...request};
    return {ok: true, json: async () => ({access_token: token, token_type: 'Bearer', expires_in: 3600})};
  });
  await auth.signIn();
  const authorize = new URL(location.destination);
  assert.equal(authorize.searchParams.get('code_challenge_method'), 'S256');
  location.href = `https://exam.example/?code=one-time&state=${authorize.searchParams.get('state')}`;
  assert.equal(await auth.completeCallback(), true);
  assert.equal(history.path, '/');
  assert.equal(tokenRequest.url, 'https://auth.example/oauth2/token');
  assert.equal(tokenRequest.body.get('code'), 'one-time');
  assert.equal(auth.accessToken(), token);
  assert.equal(auth.owner, 'user-id');
  assert.equal(data.size, 0);
  auth.signOut();
  assert.equal(new URL(location.destination).pathname, '/logout');
  assert.throws(() => auth.accessToken(), /Sign in/);
});

test('rejects invalid OAuth state before token exchange', async () => {
  const {auth, location} = fixture(async () => { throw new Error('unexpected network call'); });
  await auth.signIn();
  location.href = 'https://exam.example/?code=one-time&state=wrong';
  await assert.rejects(auth.completeCallback(), /did not match/);
});

test('rejects sign-in endpoints and callbacks with unsafe origins', () => {
  assert.throws(() => new ExamAuth({domain: 'http://auth.example', clientId: 'a', redirectUri: 'https://exam.example/', location: {origin: 'https://exam.example'}}));
  assert.throws(() => new ExamAuth({domain: 'https://auth.example', clientId: 'a', redirectUri: 'https://other.example/', location: {origin: 'https://exam.example'}}));
});
