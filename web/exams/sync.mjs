/**
 * Serial attempt outbox. The storage adapter must durably persist operations and
 * atomically update the snapshot when acknowledging an operation. It is scoped
 * to one signed-in owner and one attempt by the caller.
 */
export class AttemptSync {
  constructor({api, storage, attemptId, deviceId, uuid = () => crypto.randomUUID()}) {
    this.api = api;
    this.storage = storage;
    this.attemptId = attemptId;
    this.deviceId = deviceId;
    this.uuid = uuid;
    this.running = null;
  }

  async enqueueUpdate(patch) {
    if (!patch || typeof patch !== 'object' || Array.isArray(patch)) throw new TypeError('Invalid attempt patch');
    const allowed = new Set(['responses', 'progress', 'state']);
    if (Object.keys(patch).some(key => !allowed.has(key))) throw new TypeError('Unsupported attempt patch');
    return this.storage.append({id: this.uuid(), kind: 'update', body: structuredClone(patch)});
  }

  async enqueueSubmit(sectionId) {
    if (sectionId !== undefined && (typeof sectionId !== 'string' || !sectionId)) throw new TypeError('Invalid section');
    return this.storage.append({id: this.uuid(), kind: 'submit', body: sectionId === undefined ? {} : {section_id: sectionId}});
  }

  /** One runner per instance; an error leaves the operation available for explicit retry. */
  flush() {
    if (this.running) return this.running;
    this.running = this.#flush().finally(() => { this.running = null; });
    return this.running;
  }

  async #flush() {
    while (true) {
      // prepareNext atomically assigns base_version from the saved server snapshot
      // once; a retry must reuse the exact same request and change_id.
      const operation = await this.storage.prepareNext(this.deviceId);
      if (!operation) return this.storage.getSnapshot();
      let snapshot;
      try {
        if (operation.kind === 'update') snapshot = await this.api.updateAttempt(this.attemptId, operation.request);
        else if (operation.kind === 'submit') snapshot = await this.api.submitAttempt(this.attemptId, operation.request);
        else throw new Error('Unsupported saved operation');
      } catch (error) {
        if (error && typeof error === 'object') error.changeId = operation.id;
        throw error;
      }
      if (!snapshot || snapshot.id !== this.attemptId || !Number.isInteger(snapshot.version)) throw new Error('Invalid attempt snapshot');
      await this.storage.acknowledge(operation.id, snapshot);
    }
  }
}
