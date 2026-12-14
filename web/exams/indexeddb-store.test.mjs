import assert from 'node:assert/strict';
import {test} from 'node:test';
import {IndexedDbAttemptStore} from './indexeddb-store.mjs';

// Small test double for transaction callbacks; real-browser acceptance remains required.
class TestDatabase {
  constructor() { this.records = new Map(); }
  transaction() {
    const tx = {error: null, abort() { queueMicrotask(() => tx.onabort?.()); }};
    tx.objectStore = () => ({
      get: key => {
        const request = {};
        queueMicrotask(() => {
          request.result = this.records.has(key) ? structuredClone(this.records.get(key)) : undefined;
          request.onsuccess?.();
          queueMicrotask(() => tx.oncomplete?.());
        });
        return request;
      },
      put: value => this.records.set(value.scope, structuredClone(value))
    });
    return tx;
  }
}

test('conflict resolution explicitly rebases with fresh IDs and owner-scoped state', async () => {
  const db = new TestDatabase();
  const store = new IndexedDbAttemptStore(db, 'alice', 'attempt');
  const another = new IndexedDbAttemptStore(db, 'bob', 'attempt');
  await store.initialize({id: 'attempt', version: 1, responses: {q: 'server'}});
  await store.append({id: 'old', kind: 'update', body: {responses: {q: 'local'}}});
  const original = await store.prepareNext('device');
  assert.equal(original.request.base_version, 1);
  const server = {id: 'attempt', version: 5, responses: {q: 'elsewhere'}};
  await store.resolveConflict('old', server, {keepLocal: true, takeover: true, uuid: () => 'new'});
  const retry = await store.prepareNext('device');
  assert.equal(retry.id, 'new');
  assert.equal(retry.request.base_version, 5);
  assert.equal(retry.request.takeover, true);
  assert.deepEqual(retry.request.responses, {q: 'local'});
  assert.equal(await another.getSnapshot(), null);
});

test('choosing server explicitly removes queued changes', async () => {
  const store = new IndexedDbAttemptStore(new TestDatabase(), 'alice', 'attempt');
  await store.initialize({id: 'attempt', version: 1});
  await store.append({id: 'old', kind: 'update', body: {responses: {q: 'local'}}});
  await store.resolveConflict('old', {id: 'attempt', version: 3}, {keepLocal: false});
  assert.deepEqual(await store.getPending(), []);
  assert.equal((await store.getSnapshot()).version, 3);
});

test('a rejected answer is replaced with a fresh ID without dropping later work', async () => {
  const store = new IndexedDbAttemptStore(new TestDatabase(), 'alice', 'attempt');
  await store.initialize({id: 'attempt', version: 3});
  await store.append({id: 'invalid', kind: 'update', body: {responses: {q: '1 2 3'}}});
  await store.append({id: 'other', kind: 'update', body: {responses: {r: 'value'}}});
  await store.prepareNext('device');
  await store.replaceRejectedAnswer('invalid', 'q', '1 2', 'corrected');
  const pending = await store.getPending();
  assert.deepEqual(pending.map(value => value.id), ['corrected', 'other']);
  const next = await store.prepareNext('device');
  assert.equal(next.request.base_version, 3);
  assert.deepEqual(next.request.responses, {q: '1 2'});
});

test('only discards a rejected answer when a later saved answer replaces it', async () => {
  const store = new IndexedDbAttemptStore(new TestDatabase(), 'alice', 'attempt');
  await store.initialize({id: 'attempt', version: 1});
  await store.append({id: 'old', kind: 'update', body: {responses: {q: 'bad'}}});
  await store.append({id: 'new', kind: 'update', body: {responses: {q: 'good'}}});
  await store.discardSupersededRejection('old', 'q');
  assert.deepEqual((await store.getPending()).map(value => value.id), ['new']);
});
