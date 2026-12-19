import assert from 'node:assert/strict';
import {test} from 'node:test';
import {audioOccurrences, diff, filterQuery, formatMs, markerSymbols, markers, pageOfTarget, patchOperations, splitTarget, targetOfPath, targetsOf, valueAt} from './review.mjs';

const exam = () => ({
  id: 'e', title: 'Exam', sections: [{id: 'listening', title: 'Słuchanie', tasks: [{
    id: 'listening-I', label: 'I', source_refs: [{source_id: 'paper', page: 3}],
    items: [{id: 'listening-I-1', label: '1', prompt: 'A'}, {id: 'listening-I-2', label: '2', prompt: 'B'}],
    blocks: [{id: 'b1', type: 'image', path: 'evidence/paper/page-007.png', source_refs: [{source_id: 'paper', page: 7}]}],
    options: [{id: 'o1', label: 'a', text: 'x'}],
  }]}],
});
const audio = {tasks: [{task_label: 'I', occurrences: [{start_ms: 1000, end_ms: 61000}, {start_ms: 5, end_ms: 5}]}]};

test('targets cover every element with stable id paths', () => {
  const targets = targetsOf(exam(), audio);
  assert.equal(targets.get('item:listening-I-2').path, '/exam/sections/@listening/tasks/@listening-I/items/@listening-I-2');
  assert.equal(targets.get('option:o1').parent, 'task:listening-I');
  assert.equal(targets.get('audio:I').path, '/audio/tasks/@I');
  assert.deepEqual(splitTarget('item:x#prompt'), {target: 'item:x', field: 'prompt'});
  assert.deepEqual(pageOfTarget(targets, 'item:listening-I-1'), {page: 3, path: 'evidence/paper/page-003.png'});
  assert.equal(pageOfTarget(targets, 'block:b1').page, 7);
  assert.equal(pageOfTarget(targets, 'exam'), null);
});

test('markers fold fields and rank system severities', () => {
  const rows = markers([
    {target: 'item:a#prompt', kind: 'question', status: 'open'},
    {target: 'item:a', kind: 'issue', status: 'open'},
    {target: 'item:a', kind: 'info', status: 'resolved'},
  ], [{target: 'item:a', severity: 'warning'}, {target: 'item:a', severity: 'blocker'}, {target: 'exam', severity: 'info'}]);
  const a = rows.get('item:a');
  assert.deepEqual([a.question, a.issue, a.info, a.resolved, a.system, a.severity], [1, 1, 0, 1, 2, 'blocker']);
  assert.deepEqual(markerSymbols(a).map(m => `${m.symbol}${m.system ? 's' : ''}`), ['!', '!s', '?']);
  assert.deepEqual(markerSymbols(rows.get('exam')).map(m => m.kind), ['info']);
  assert.deepEqual(markerSymbols(undefined), []);
});

test('diff compares id arrays by id and reports reorders once', () => {
  const before = exam(), after = exam();
  const items = after.sections[0].tasks[0].items;
  items.reverse();
  items[0].prompt = 'B2';
  items.push({id: 'listening-I-3', label: '3', prompt: 'C'});
  after.sections[0].tasks[0].blocks = [];
  const changes = diff(before, after);
  assert.deepEqual(changes.map(c => `${c.op} ${c.path}`), [
    'replace /sections/@listening/tasks/@listening-I/items/@listening-I-2/prompt',
    'add /sections/@listening/tasks/@listening-I/items/@listening-I-3',
    'reorder /sections/@listening/tasks/@listening-I/items',
    'replace /sections/@listening/tasks/@listening-I/blocks',
  ]);
  assert.deepEqual(diff(before, exam()), []);
});

test('patch operations rebuild the edited element', () => {
  const before = exam().sections[0].tasks[0], after = structuredClone(before);
  after.title = 'New';
  after.items[0].prompt = 'A2';
  after.items.splice(1, 0, {id: 'n', label: '1a', prompt: 'N'});
  delete after.options;
  const base = '/exam/sections/@listening/tasks/@listening-I';
  const operations = patchOperations(base, before, after);
  assert.deepEqual(operations.map(o => `${o.op} ${o.path}`), [
    `replace ${base}/items/@listening-I-1/prompt`,
    `add ${base}/items/-`,
    `replace ${base}/items`,
    `remove ${base}/options`,
    `add ${base}/title`,
  ]);
  assert.deepEqual(operations[2].value.map(i => i.id), ['listening-I-1', 'n', 'listening-I-2']);
  assert.deepEqual(patchOperations(base, before, structuredClone(before)), []);
});

test('paths map back to targets and values', () => {
  const value = exam();
  assert.equal(targetOfPath('/exam/sections/@listening/tasks/@listening-I/items/@listening-I-2/prompt', value), 'item:listening-I-2');
  assert.equal(targetOfPath('/exam/sections/0/tasks/0/max_score_units', value), 'task:listening-I');
  assert.equal(targetOfPath('/exam/review/quality_flags', value), 'exam');
  assert.equal(targetOfPath('/audio/tasks/@I/occurrences/0/end_ms', value), 'audio:I');
  assert.equal(valueAt(value, '/sections/@listening/tasks/@listening-I/items/1/prompt'), 'B');
  assert.equal(valueAt(value, '/sections/@nope/title'), undefined);
});

test('formatting helpers', () => {
  assert.equal(audioOccurrences(audio, 'I').length, 1);
  assert.equal(formatMs(61000), '1:01');
  assert.equal(filterQuery({q: 'b1', level: '', ready: false, deferred: null}), 'q=b1&ready=false');
});

test('key text and review answers', async () => {
  const {keyAnswers, keyText} = await import('./review.mjs');
  const task = {options: [{id: 'o1', label: 'a', text: 'tak'}]};
  assert.equal(keyText({response_type: 'single_choice', grading: {mode: 'exact', accepted_answers: ['o1']}}, task), 'a) tak');
  assert.equal(keyText({response_type: 'text', grading: {mode: 'token_membership', accepted_answers: ['x', 'y']}}, task), 'x, y');
  assert.equal(keyText({response_type: 'text', grading: {mode: 'ai_stub', reference_answer: 'Wzór'}}, task), 'Wzór');
  assert.equal(keyText({response_type: 'text', grading: {mode: 'manual'}}, task), '');
  assert.deepEqual(keyAnswers({sections: [{tasks: [{items: [{id: 'i', grading: {accepted_answers: ['o1']}}, {id: 'j', grading: {}}]}]}]}), {i: 'o1'});
});
