import assert from 'node:assert/strict';
import {test} from 'node:test';
import {createRenderer, imageView, layout, points} from './exam-render.mjs';

const task = {id: 't', label: 'I', instruction: 'Do <it>', max_score_units: 200, presentation: {layout: 'inline_choices'},
  options: [{id: 'o1', label: 'a', text: 'tak'}, {id: 'o2', label: 'b', text: 'nie'}],
  blocks: [{id: 'b', type: 'paragraph', text: 'Text {{i1}} end'}],
  items: [{id: 'i1', label: '1', response_type: 'single_choice', option_ids: ['o1', 'o2']}, {id: 'i2', label: '2', prompt: 'Q', response_type: 'text', max_score_units: 100}]};

test('renders tasks with targets for review markers and escapes text', () => {
  const html = createRenderer({answers: {i1: 'o2'}, disabled: true}).renderTask(task);
  for (const target of ['task:t', 'block:b', 'item:i1', 'item:i2', 'option:o1']) assert.ok(html.includes(`data-target="${target}"`), target);
  assert.ok(html.includes('Do &lt;it&gt;'));
  assert.match(html, /value="o2" checked disabled/);
  assert.equal(layout({interaction_type: 'true_false'}), 'true_false_table');
  assert.equal(points(150), '1,5');
});

test('feedback hook and image regions', () => {
  const html = createRenderer({submitted: true, feedback: item => `<i>${item.id}</i>`}).renderTask({...task, presentation: {layout: 'question_list'}});
  assert.ok(html.includes('<i>i2</i>'));
  assert.deepEqual(imageView({image_region: [0.5, 0.5, 0.25, 0.5], image_page_size: [100, 200]}), [50, 100, 25, 100]);
  assert.equal(imageView({image_region: [0.9, 0, 0.2, 1], image_page_size: [1, 1]}), null);
  const figure = createRenderer({assetUrl: path => `https://cdn.example/${path}`}).block({id: 'img', type: 'image', path: 'evidence/p.png'}, task);
  assert.ok(figure.includes('src="https://cdn.example/evidence/p.png"'));
});
