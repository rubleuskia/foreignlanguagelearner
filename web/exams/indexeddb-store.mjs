/** Durable attempt snapshot and outbox, partitioned by authenticated owner. */
export class IndexedDbAttemptStore {
  constructor(db, owner, attemptId) {
    if (typeof owner !== 'string' || !owner || typeof attemptId !== 'string' || !attemptId) throw new TypeError('Owner and attempt ID are required');
    this.db = db;
    this.scope = JSON.stringify([owner, attemptId]);
    this.attemptId = attemptId;
  }

  static open(owner, attemptId, indexedDb = globalThis.indexedDB) {
    if (!indexedDb) return Promise.reject(new Error('IndexedDB unavailable'));
    return new Promise((resolve, reject) => {
      const request = indexedDb.open('exam-attempts', 1);
      request.onupgradeneeded = () => request.result.createObjectStore('attempts', {keyPath: 'scope'});
      request.onerror = () => reject(request.error);
      request.onblocked = () => reject(new Error('Exam storage is blocked by another tab'));
      request.onsuccess = () => resolve(new IndexedDbAttemptStore(request.result, owner, attemptId));
    });
  }

  initialize(snapshot) {
    if (!snapshot || snapshot.id !== this.attemptId || !Number.isInteger(snapshot.version)) throw new TypeError('Invalid attempt snapshot');
    return this.#transaction('readwrite', (record, put) => {
      if (!record) record = {scope: this.scope, snapshot: structuredClone(snapshot), pending: []};
      else if (record.pending.length === 0 && snapshot.version >= record.snapshot.version) record.snapshot = structuredClone(snapshot);
      put(record);
      return structuredClone(record.snapshot);
    });
  }

  append(operation) {
    return this.#transaction('readwrite', (record, put) => {
      if (!record) throw new Error('Attempt storage has not been initialized');
      if (record.pending.some(existing => existing.id === operation.id)) throw new Error('Duplicate change ID');
      record.pending.push(structuredClone(operation));
      put(record);
      return operation.id;
    });
  }

  getSnapshot() {
    return this.#transaction('readonly', record => record ? structuredClone(record.snapshot) : null);
  }

  getPending() {
    return this.#transaction('readonly', record => record ? structuredClone(record.pending) : []);
  }

  /** Remove a server-rejected update only if a later saved update replaces that answer. */
  discardSupersededRejection(expectedChangeId, itemId) {
    return this.#transaction('readwrite', (record, put) => {
      const first = record?.pending[0];
      const later = record?.pending.slice(1).some(operation => Object.hasOwn(operation.body.responses ?? {}, itemId));
      if (!first || first.id !== expectedChangeId || first.kind !== 'update' || Object.keys(first.body.responses ?? {}).length !== 1 ||
          Object.keys(first.body).some(key => key !== 'responses') || !Object.hasOwn(first.body.responses, itemId) || !later)
        throw new Error('Rejected update is no longer safely replaceable');
      record.pending.shift(); put(record);
    });
  }

  /** Preserve queue order while replacing a server-rejected answer with an explicit correction. */
  replaceRejectedAnswer(expectedChangeId, itemId, value, newChangeId) {
    return this.#transaction('readwrite', (record, put) => {
      const first = record?.pending[0];
      if (!first || first.id !== expectedChangeId || first.kind !== 'update' || Object.keys(first.body.responses ?? {}).length !== 1 ||
          !Object.hasOwn(first.body.responses, itemId) || record.pending.some(operation => operation.id === newChangeId))
        throw new Error('Rejected update changed in another tab');
      record.pending[0] = {id: newChangeId, kind: first.kind, body: {...first.body, responses: {[itemId]: structuredClone(value)}}};
      put(record);
    });
  }

  prepareNext(deviceId) {
    return this.#transaction('readwrite', (record, put) => {
      if (!record) throw new Error('Attempt storage has not been initialized');
      const operation = record.pending[0];
      if (!operation) return null;
      if (!operation.request) {
        operation.request = {...operation.body, base_version: record.snapshot.version, change_id: operation.id, device_id: deviceId};
        put(record);
      }
      return structuredClone(operation);
    });
  }

  acknowledge(id, snapshot) {
    if (!snapshot || snapshot.id !== this.attemptId || !Number.isInteger(snapshot.version)) throw new TypeError('Invalid attempt snapshot');
    return this.#transaction('readwrite', (record, put) => {
      if (!record) throw new Error('Attempt storage has not been initialized');
      if (record.pending[0]?.id !== id) {
        // Another tab may already have acknowledged the same idempotent request.
        if (!record.pending.some(operation => operation.id === id) && record.snapshot.version >= snapshot.version) return;
        throw new Error('Attempt outbox is out of order');
      }
      record.pending.shift();
      record.snapshot = structuredClone(snapshot);
      put(record);
    });
  }

  /** Explicit conflict resolution; never reuses a change ID with a different body. */
  resolveConflict(expectedChangeId, serverSnapshot, {keepLocal, takeover = false, uuid = () => crypto.randomUUID()}) {
    if (!serverSnapshot || serverSnapshot.id !== this.attemptId || !Number.isInteger(serverSnapshot.version)) throw new TypeError('Invalid attempt snapshot');
    return this.#transaction('readwrite', (record, put) => {
      if (!record || record.pending[0]?.id !== expectedChangeId) throw new Error('The saved conflict changed in another tab');
      if (record.snapshot.version > serverSnapshot.version) throw new Error('The saved server version changed in another tab');
      record.snapshot = structuredClone(serverSnapshot);
      if (keepLocal) {
        record.pending = record.pending.map((operation, index) => ({id: uuid(), kind: operation.kind,
          body: {...operation.body, ...(index === 0 && takeover ? {takeover: true} : {})}}));
      } else record.pending = [];
      put(record);
      return structuredClone(record.snapshot);
    });
  }

  close() { this.db.close(); }

  #transaction(mode, action) {
    return new Promise((resolve, reject) => {
      const transaction = this.db.transaction('attempts', mode);
      const store = transaction.objectStore('attempts');
      const request = store.get(this.scope);
      let result;
      let failure;
      request.onsuccess = () => {
        try { result = action(request.result, value => store.put(value)); }
        catch (error) { failure = error; transaction.abort(); }
      };
      request.onerror = () => { failure = request.error; };
      transaction.oncomplete = () => resolve(result);
      transaction.onabort = transaction.onerror = () => reject(failure ?? transaction.error ?? new Error('Exam storage transaction failed'));
    });
  }
}
