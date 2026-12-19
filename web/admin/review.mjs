// Pure review logic of the admin website: note targets, markers, draft diff and JSON Patch operations.
// No DOM access, so it runs under `node --test`.

const arrays = {exam: ['sections'], section: ['tasks'], task: ['items', 'blocks', 'options']};
const kindOf = {sections: 'section', tasks: 'task', items: 'item', blocks: 'block', options: 'option'};

/** Splits `item:reading-I-1#prompt` into its element target and optional field. */
export function splitTarget(value) {
  const text = String(value ?? '');
  const hash = text.indexOf('#');
  return hash < 0 ? {target: text, field: null} : {target: text.slice(0, hash), field: text.slice(hash + 1) || null};
}

/** Every addressable element of a package: target → {kind, id, path, node, parent, title}. */
export function targetsOf(exam, audio = null) {
  const map = new Map();
  map.set('exam', {kind: 'exam', id: null, path: '/exam', node: exam, parent: null, title: exam?.title ?? 'Экзамен'});
  const walk = (node, kind, path, parent) => {
    for (const key of arrays[kind] ?? []) {
      for (const child of node?.[key] ?? []) {
        if (!child?.id) continue;
        const childKind = kindOf[key], childPath = `${path}/${key}/@${child.id}`;
        const title = childKind === 'section' ? child.title ?? child.id
          : childKind === 'task' ? `Задание ${child.label ?? child.id}`
          : childKind === 'item' ? `Вопрос ${child.label ?? child.id}`
          : childKind === 'option' ? `Вариант ${child.label ?? child.id}`
          : `Блок ${child.type ?? ''} ${child.id}`.trim();
        map.set(`${childKind}:${child.id}`, {kind: childKind, id: child.id, path: childPath, node: child, parent, title});
        walk(child, childKind, childPath, `${childKind}:${child.id}`);
      }
    }
  };
  walk(exam, 'exam', '/exam', 'exam');
  for (const task of audio?.tasks ?? []) {
    const label = String(task.task_label ?? '');
    if (label) map.set(`audio:${label}`, {kind: 'audio', id: label, path: `/audio/tasks/@${label}`, node: task, parent: 'exam', title: `Аудио задания ${label}`});
  }
  return map;
}

const severityRank = {blocker: 3, warning: 2, info: 1};

/**
 * Marker summary per element target (fields fold into their element):
 * open human notes by kind (`question` → ?, `info` → i, `issue` → !) and system notes by severity.
 */
export function markers(notes = [], systemNotes = []) {
  const result = new Map();
  const entry = target => {
    if (!result.has(target)) result.set(target, {question: 0, info: 0, issue: 0, resolved: 0, system: 0, severity: null});
    return result.get(target);
  };
  for (const note of notes) {
    const {target} = splitTarget(note.target);
    const row = entry(target);
    if (note.status === 'resolved') row.resolved++;
    else if (note.kind in row) row[note.kind]++;
  }
  for (const note of systemNotes) {
    const {target} = splitTarget(note.target);
    const row = entry(target);
    row.system++;
    if ((severityRank[note.severity] ?? 0) > (severityRank[row.severity] ?? 0)) row.severity = note.severity;
  }
  return result;
}

/** Symbols to draw for one marker summary, most urgent first. */
export function markerSymbols(row) {
  if (!row) return [];
  const symbols = [];
  if (row.issue) symbols.push({symbol: '!', kind: 'issue', count: row.issue, system: false});
  if (row.severity === 'blocker' || row.severity === 'warning')
    symbols.push({symbol: '!', kind: row.severity, count: row.system, system: true});
  if (row.question) symbols.push({symbol: '?', kind: 'question', count: row.question, system: false});
  if (row.info) symbols.push({symbol: 'i', kind: 'info', count: row.info, system: false});
  if (row.severity === 'info') symbols.push({symbol: 'i', kind: 'info', count: row.system, system: true});
  return symbols;
}

const isObject = value => value !== null && typeof value === 'object' && !Array.isArray(value);
const keyed = array => array.length > 0 && array.every(value => isObject(value) && (typeof value.id === 'string' || typeof value.task_label === 'string'));
const keyOf = value => value.id ?? value.task_label;
const escapeSegment = segment => String(segment).replace(/~/g, '~0').replace(/\//g, '~1');

/**
 * Structural difference between two documents. Arrays of objects with `id` (or `task_label`)
 * are compared by id, so moving an item is not reported as a change of every later item.
 * Returns [{op: 'add'|'remove'|'replace', path, before, after}] with `@id` path segments.
 */
export function diff(before, after, path = '', limit = 2000, out = []) {
  if (out.length >= limit) return out;
  if (JSON.stringify(before) === JSON.stringify(after)) return out;
  if (isObject(before) && isObject(after)) {
    for (const key of new Set([...Object.keys(before), ...Object.keys(after)])) {
      const child = `${path}/${escapeSegment(key)}`;
      if (!(key in after)) out.push({op: 'remove', path: child, before: before[key], after: undefined});
      else if (!(key in before)) out.push({op: 'add', path: child, before: undefined, after: after[key]});
      else diff(before[key], after[key], child, limit, out);
    }
    return out;
  }
  if (Array.isArray(before) && Array.isArray(after) && keyed(before) && keyed(after)) {
    const old = new Map(before.map(value => [keyOf(value), value]));
    const next = new Map(after.map(value => [keyOf(value), value]));
    for (const [key, value] of old) if (!next.has(key)) out.push({op: 'remove', path: `${path}/@${escapeSegment(key)}`, before: value, after: undefined});
    for (const [key, value] of next) {
      if (!old.has(key)) out.push({op: 'add', path: `${path}/@${escapeSegment(key)}`, before: undefined, after: value});
      else diff(old.get(key), value, `${path}/@${escapeSegment(key)}`, limit, out);
    }
    // After removes and appends the array reads: kept elements in old order, then new ones.
    const expected = [...before.map(keyOf).filter(key => next.has(key)), ...after.map(keyOf).filter(key => !old.has(key))];
    if (expected.join('\n') !== after.map(keyOf).join('\n')) out.push({op: 'reorder', path, before: before.map(keyOf), after: after.map(keyOf)});
    return out;
  }
  out.push({op: 'replace', path, before, after});
  return out;
}

/**
 * JSON Patch operations that turn `before` into `after` for the element at `basePath`.
 * Reorders of id arrays become a single `replace` of that array (positions are renumbered by the server).
 */
export function patchOperations(basePath, before, after) {
  const operations = [];
  for (const change of diff(before, after, basePath)) {
    if (change.op === 'remove') operations.push({op: 'remove', path: change.path});
    else if (change.op === 'add') operations.push({op: 'add', path: appendPath(change.path), value: change.after});
    else if (change.op === 'replace') operations.push({op: 'replace', path: change.path, value: change.after});
    else operations.push({op: 'replace', path: change.path, value: valueAt(after, change.path.slice(basePath.length))});
  }
  return operations;
}

// Adding an element addressed by a new id appends it to the array.
function appendPath(path) {
  const segments = path.split('/');
  return segments.at(-1).startsWith('@') ? [...segments.slice(0, -1), '-'].join('/') : path;
}

/** Reads a JSON pointer with `@id` segments from a value. */
export function valueAt(document, pointer) {
  if (!pointer) return document;
  let current = document;
  for (const raw of pointer.split('/').slice(1)) {
    const segment = raw.replace(/~1/g, '/').replace(/~0/g, '~');
    if (Array.isArray(current)) current = segment.startsWith('@') ? current.find(value => value && keyOf(value) === segment.slice(1)) : current[Number(segment)];
    else current = current?.[segment];
    if (current === undefined) return undefined;
  }
  return current;
}

/** The note target an error or change path refers to: the deepest element with an id on the path. */
export function targetOfPath(path, exam) {
  const segments = String(path ?? '').split('/').slice(1);
  if (segments[0] === 'audio') {
    const label = segments[2]?.startsWith('@') ? segments[2].slice(1) : null;
    return label ? `audio:${label}` : 'exam';
  }
  let target = 'exam', current = {exam};
  let kind = null;
  for (const segment of segments) {
    if (Array.isArray(current)) {
      const element = segment.startsWith('@') ? current.find(value => value?.id === segment.slice(1)) : current[Number(segment)];
      if (element?.id && kind) target = `${kind}:${element.id}`;
      current = element;
    } else {
      kind = kindOf[segment] ?? null;
      current = current?.[segment];
    }
    if (current === undefined) break;
  }
  return target;
}

/** Path of the page image rendered for a source reference (`evidence/paper/page-007.png`). */
export function pageImage(refs) {
  const ref = (refs ?? []).find(value => value?.source_id === 'paper' && Number.isInteger(value.page) && value.page > 0);
  return ref ? {page: ref.page, path: `evidence/paper/page-${String(ref.page).padStart(3, '0')}.png`} : null;
}

/** First paper page referenced by a target or its ancestors. */
export function pageOfTarget(targets, target) {
  for (let current = targets.get(target); current; current = targets.get(current.parent)) {
    const page = pageImage(current.node?.source_refs ?? current.node?.presentation?.source_refs);
    if (page) return page;
  }
  return null;
}

/** Audio occurrences for a task label, with millisecond bounds. */
export function audioOccurrences(audio, label) {
  return ((audio?.tasks ?? []).find(task => String(task.task_label) === String(label))?.occurrences ?? [])
    .filter(value => Number.isFinite(value.start_ms) && Number.isFinite(value.end_ms) && value.end_ms > value.start_ms);
}

export function formatMs(ms) {
  const total = Math.max(0, Math.round(Number(ms) / 1000));
  return `${Math.floor(total / 60)}:${String(total % 60).padStart(2, '0')}`;
}

/** Dashboard query string from filter values; empty values are left out. */
export function filterQuery(filters) {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(filters ?? {})) {
    if (value !== '' && value !== null && value !== undefined) params.set(key, String(value));
  }
  return params.toString();
}

const optionLabel = (task, id) => {
  const option = (task.options ?? []).find(value => value.id === id);
  return option ? `${option.label ? `${option.label}) ` : ''}${option.text ?? ''}` : String(id);
};

/** Answers that pre-fill the rendered task in review mode, so the key is visible in place. */
export function keyAnswers(exam) {
  const answers = {};
  for (const section of exam?.sections ?? []) for (const task of section.tasks ?? []) for (const item of task.items ?? []) {
    const first = item.grading?.accepted_answers?.[0];
    if (typeof first === 'string') answers[item.id] = item.grading?.mode === 'token_membership' ? item.grading.accepted_answers.join(', ') : first;
  }
  return answers;
}

/** Human-readable key of an item: accepted answers, AI reference or manual rubric. */
export function keyText(item, task) {
  const grading = item.grading ?? {};
  const accepted = grading.accepted_answers ?? [];
  if (accepted.length) {
    if (grading.mode === 'token_membership') return accepted.join(', ');
    return accepted.map(value => Array.isArray(value) ? value.map(id => optionLabel(task, id)).join(', ')
      : String(item.response_type ?? '').includes('choice') ? optionLabel(task, value) : String(value)).join(' / ');
  }
  const reference = grading.reference_answer;
  if (reference !== undefined && reference !== null)
    return Array.isArray(reference) ? reference.map(id => optionLabel(task, id)).join(', ') : typeof reference === 'object' ? JSON.stringify(reference) : String(reference);
  return '';
}
