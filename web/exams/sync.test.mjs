import assert from 'node:assert/strict';
import {test} from 'node:test';
import {AttemptSync} from './sync.mjs';

class TestStorage {
  constructor(snapshot) { this.snapshot = structuredClone(snapshot); this.pending = []; }
  async append(operation) { this.pending.push(structuredClone(operation)); return operation.id; }
  async getSnapshot() { return structuredClone(this.snapshot); }
  async prepareNext(deviceId) {
    const operation = this.pending[0];
    if (!operation) return null;
    operation.request ??= {...operation.body, base_version: this.snapshot.version, change_id: operation.id, device_id: deviceId};
    return structuredClone(operation);
  }
  async acknowledge(id, snapshot) {
    assert.equal(this.pending[0]?.id, id);
    this.snapshot = structuredClone(snapshot);
    this.pending.shift();
  }
}

test('saves before sending, serializes versions and submission', async () => {
  const storage = new TestStorage({id: 'attempt', version: 1});
  const seen = [];
  const api = {
    async updateAttempt(id, body) { assert.equal(storage.pending.length, 2); seen.push(structuredClone(body)); return {id, version: 2}; },
    async submitAttempt(id, body) { seen.push(structuredClone(body)); return {id, version: 3}; }
  };
  let number = 0;
  const sync = new AttemptSync({api, storage, attemptId: 'attempt', deviceId: 'device', uuid: () => String(++number)});
  await sync.enqueueUpdate({responses: {q: 'a'}});
  await sync.enqueueSubmit('reading');
  const result = await sync.flush();
  assert.equal(result.version, 3);
  assert.deepEqual(seen.map(request => request.base_version), [1, 2]);
  assert.deepEqual(seen.map(request => request.change_id), ['1', '2']);
  assert.equal(storage.pending.length, 0);
});

test('network uncertainty retains identical request for an explicit retry', async () => {
  const storage = new TestStorage({id: 'attempt', version: 7});
  const seen = [];
  const api = {async updateAttempt(id, body) { seen.push(structuredClone(body)); if (seen.length === 1) throw new Error('network'); return {id, version: 8}; }};
  const sync = new AttemptSync({api, storage, attemptId: 'attempt', deviceId: 'device', uuid: () => 'change-id'});
  await sync.enqueueUpdate({responses: {q: 'a'}});
  await assert.rejects(sync.flush(), /network/);
  assert.equal(storage.pending.length, 1);
  await sync.flush();
  assert.deepEqual(seen[0], seen[1]);
  assert.equal(storage.pending.length, 0);
});

test('conflicts leave the draft and do not silently overwrite it', async () => {
  const storage = new TestStorage({id: 'attempt', version: 3});
  const error = Object.assign(new Error('EXAM_ATTEMPT_CONFLICT'), {status: 409});
  const sync = new AttemptSync({api: {async updateAttempt() { throw error; }}, storage, attemptId: 'attempt', deviceId: 'device', uuid: () => 'change'});
  await sync.enqueueUpdate({responses: {q: 'my answer'}});
  await assert.rejects(sync.flush(), e => e === error);
  assert.equal(error.changeId, 'change');
  assert.equal(storage.pending[0].body.responses.q, 'my answer');
  assert.equal(storage.snapshot.version, 3);
});
