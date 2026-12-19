// Exam layout renderer shared by the exam digitizer preview and the admin website.
// Pure string rendering: the caller supplies answers, feedback, asset URLs and source links via `ctx`.
// Every rendered element that maps to a package node carries `data-target` (`task:<id>`, `item:<id>`,
// `block:<id>`, `option:<id>`), so the admin page can attach review markers without its own renderer.

export const esc = value => String(value ?? '').replace(/[&<>"']/g, char => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[char]));
export const points = units => {
  if (units === null || units === undefined) return '—';
  const value = Number(units) / 100;
  return Number.isInteger(value) ? String(value) : value.toFixed(2).replace(/0$/, '').replace('.', ',');
};
export const layout = t => t.presentation?.layout ?? (t.interaction_type === 'true_false' ? 'true_false_table' : 'question_list');
export const option = (t, id) => (t.options ?? []).find(o => o.id === id);
export const optionText = (t, id) => { const o = option(t, id); return o ? `${o.label ? `${o.label}) ` : ''}${o.text ?? ''}` : String(id); };
export const target = (kind, id) => id ? ` data-target="${esc(`${kind}:${id}`)}"` : '';

/** Returns the image_region view box in page pixels, or null when the block has no valid region. */
export function imageView(b) {
  const r = b.image_region, size = b.image_page_size;
  if (!(Array.isArray(r) && r.length === 4 && r.every(v => Number.isFinite(v) && v >= 0 && v <= 1) && r[2] > 0 && r[3] > 0 &&
    r[0] + r[2] <= 1.000001 && r[1] + r[3] <= 1.000001 && Array.isArray(size) && size.length === 2 && size.every(v => Number.isFinite(v) && v > 0))) return null;
  return [r[0] * size[0], r[1] * size[1], r[2] * size[0], r[3] * size[1]];
}

const defaults = {
  answers: {}, submitted: false, disabled: false,
  feedback: () => '', sourceLink: () => '', taskAudio: () => '',
  assetUrl: path => `/${String(path).split('/').map(encodeURIComponent).join('/')}`,
};

export function createRenderer(options = {}) {
  const ctx = {...defaults, ...options};
  const answers = () => (typeof ctx.answers === 'function' ? ctx.answers() : ctx.answers) ?? {};
  const isSubmitted = () => typeof ctx.submitted === 'function' ? ctx.submitted() : ctx.submitted;
  const disabled = () => isSubmitted() || ctx.disabled ? 'disabled' : '';
  const feedback = (item, task, compact) => ctx.feedback(item, task, compact) ?? '';

  function field(item, task, kind) {
    const value = answers()[item.id] ?? '', label = `Odpowiedź ${item.label}, zadanie ${task.label}`;
    if (kind === 'inline_choices' && item.response_type === 'single_choice')
      return `<span class="inline-field-wrap word-choice-wrap" id="item-${esc(item.id)}"${target('item', item.id)}><sup>${esc(item.label)}</sup><span class="inline-choice-group" role="radiogroup" aria-label="${esc(label)}">(${(item.option_ids ?? []).map(id => `<label class="inline-word-option"${target('option', id)}><input type="radio" name="${esc(item.id)}" data-item="${esc(item.id)}" value="${esc(id)}" ${value === id ? 'checked' : ''} ${disabled()}><span>${esc(option(task, id)?.text ?? id)}</span></label>`).join(', ')})</span></span>`;
    const short = ['letter', 'number'].includes(task.presentation?.input_format ?? task.presentation?.input_kind);
    return `<span class="inline-field-wrap" id="item-${esc(item.id)}"${target('item', item.id)}><sup>${esc(item.label)}</sup><input class="inline-gap ${short ? 'short-gap' : ''}" data-item="${esc(item.id)}" type="text" value="${esc(value)}" placeholder="…" aria-label="${esc(label)}" autocomplete="off" spellcheck="false" ${short ? 'maxlength="2"' : ''} ${disabled()}></span>`;
  }

  function content(text, task, underline, underlines = []) {
    let html = esc(text).replace(/\{\{([^}]+)\}\}/gu, (_, id) => { const item = (task.items ?? []).find(i => i.id === id); return item ? field(item, task, layout(task)) : ''; })
      .replace(/\[PRZYKŁAD:\s*([A-Za-z0-9])\]/gu, (_, answer) => `<span class="worked-inline-example"><span class="worked-example-value">${answer}</span><sup>przykład</sup></span>`)
      .replace(/\[PRZYKŁAD:\s*([^\]]+)\]/gu, (_, value) => `<span class="inline-example">Przykład: ${value}</span>`);
    for (const fragment of [...(underlines ?? []), ...(underline ? [underline] : [])]) {
      if (fragment) html = html.replace(esc(fragment), `<u class="source-underline">${esc(fragment)}</u>`);
    }
    return html;
  }

  function block(b, t) {
    if (b.type === 'image') {
      const path = b.path ?? b.asset_path;
      if (!path) return `<p${target('block', b.id)}>${ctx.sourceLink(b.source_refs, 'Ilustracja w oryginale ↗')}</p>`;
      const src = ctx.assetUrl(path), label = esc(b.alt ?? b.text ?? 'Ilustracja z arkusza');
      const view = imageView(b);
      if (view) {
        const size = b.image_page_size;
        return `<figure${target('block', b.id)}><svg class="source-image" role="img" aria-label="${label}" viewBox="${view.join(' ')}"><image href="${esc(src ?? '')}" width="${size[0]}" height="${size[1]}" preserveAspectRatio="none"/></svg></figure>`;
      }
      return `<figure${target('block', b.id)}><img class="source-image" src="${esc(src ?? '')}" alt="${label}"><figcaption>${ctx.sourceLink(b.source_refs)}</figcaption></figure>`;
    }
    const tag = b.type === 'heading' ? 'h3' : 'div';
    return `<${tag} class="reading-block ${esc(b.type ?? '')} ${b.role === 'attribution' ? 'attribution' : ''}"${target('block', b.id)}>${content(b.text, t, b.underlined_text, b.underlined_texts)}${b.type === 'example' && b.answer !== undefined ? `<div class="example-answer">Odpowiedź: <strong>${esc(b.answer)}</strong></div>` : ''}</${tag}>`;
  }

  function bank(t, table = false) {
    if (!(t.options ?? []).length) return '';
    const examples = new Set(t.presentation?.example_option_ids ?? []);
    return table
      ? `<table class="source-table option-table"><caption>Fragmenty do wyboru</caption><tbody>${t.options.map(o => `<tr${examples.has(o.id) ? ' class="example-row"' : ''}${target('option', o.id)}><th scope="row">${esc(t.presentation?.display_codes?.[o.id] ?? o.label)}${examples.has(o.id) ? '<span class="bank-example-tag">Przykład</span>' : ''}</th><td>${esc(o.text)}</td></tr>`).join('')}</tbody></table>`
      : `<div class="word-bank">${t.options.map(o => `<span${target('option', o.id)}>${esc(o.text)}</span>`).join('')}</div>`;
  }

  function trueFalseTable(t) {
    const opts = t.options ?? [], example = (t.blocks ?? []).find(b => b.type === 'example');
    const e = example ? `<tr class="example-row"${target('block', example.id)}><th scope="row"><span class="table-example-label">PRZYKŁAD</span>${esc(example.text)}</th>${opts.map(o => `<td>${String(example.answer) === String(o.label) || String(example.answer) === String(o.text) ? '<span aria-label="Zaznaczono">×</span>' : ''}</td>`).join('')}</tr>` : '';
    return `<div class="table-scroll"><table class="source-table true-false-table"><thead><tr><th scope="col">Zdanie</th>${opts.map(o => `<th scope="col"${target('option', o.id)}>${esc(o.label)}</th>`).join('')}</tr></thead><tbody>${e}${t.items.map(i => `<tr id="item-${esc(i.id)}"${target('item', i.id)}><th scope="row"><span class="table-item-label">${esc(i.label)}.</span>${esc(i.prompt)}${feedback(i, t, true)}</th>${opts.map(o => `<td><label class="table-radio"><input type="radio" name="${esc(i.id)}" data-item="${esc(i.id)}" value="${esc(o.id)}" ${answers()[i.id] === o.id ? 'checked' : ''} ${disabled()} aria-label="${esc(`${i.label}. ${i.prompt} — ${o.label}`)}"><span aria-hidden="true"></span></label></td>`).join('')}</tr>`).join('')}</tbody></table></div>`;
  }

  function tokenTable(t) {
    const e = (t.blocks ?? []).find(b => b.type === 'example');
    return `${(t.blocks ?? []).filter(b => b.type !== 'example').map(b => block(b, t)).join('')}${bank(t, true)}<div class="table-scroll"><table class="source-table token-table"><thead><tr><th scope="col">${esc(t.presentation?.prompt_header ?? 'Opinia')}</th><th scope="col">${esc(t.presentation?.answer_header ?? 'O tym mówi')}</th></tr></thead><tbody>${e ? `<tr class="example-row"${target('block', e.id)}><th scope="row"><span class="table-example-label">PRZYKŁAD</span>${esc(e.text)}</th><td>${esc(e.answer)}</td></tr>` : ''}${t.items.map(i => `<tr id="item-${esc(i.id)}"${target('item', i.id)}><th scope="row"><span class="table-item-label">${esc(i.label)}</span>${esc(i.prompt)}${feedback(i, t, true)}</th><td><input class="table-input token-input" type="text" data-item="${esc(i.id)}" value="${esc(answers()[i.id] ?? '')}" aria-label="${esc(`Odpowiedź ${i.label}`)}" autocomplete="off" placeholder="${(i.grading?.max_tokens ?? 1) > 1 ? 'odpowiedzi' : 'odpowiedź'}" ${disabled()}><span class="field-hint">${(i.grading?.max_tokens ?? 1) > 1 ? `${i.grading.max_tokens} odpowiedzi; dowolny separator` : '1 odpowiedź'}</span></td></tr>`).join('')}</tbody></table></div>`;
  }

  function matchingTable(t) {
    const e = (t.blocks ?? []).find(b => b.type === 'example'), rows = t.presentation?.rows ?? [];
    const table = `<div class="table-scroll"><table class="source-table matching-source-table"><thead><tr><th colspan="2" scope="colgroup">I</th><th colspan="2" scope="colgroup">II</th></tr></thead><tbody>${rows.map(r => `<tr><th scope="row" class="matching-index">${esc(r.label ?? r.left_label ?? '')}</th><td>${esc(r.left ?? r.left_text ?? '')}</td><th scope="row" class="matching-index">${esc(r.right_label ?? '')}</th><td>${esc(r.right ?? r.right_text ?? '')}</td></tr>`).join('')}</tbody></table></div>`;
    return `${(t.blocks ?? []).filter(b => b.type === 'heading').map(b => block(b, t)).join('')}${table}<div class="table-scroll"><table class="source-table answer-table"><caption>${t.presentation?.input_format === 'letter' ? 'Wpisz litery odpowiedzi' : 'Wpisz numery odpowiedzi'}</caption><thead><tr><th scope="col">PRZYKŁAD</th>${t.items.map(i => `<th scope="col"${target('item', i.id)}>${esc(i.label)}.</th>`).join('')}</tr></thead><tbody><tr><td class="example-row">${esc(t.presentation?.example_answer ?? e?.answer ?? '')}</td>${t.items.map(i => `<td id="item-${esc(i.id)}"><input class="table-input short-answer" type="text" data-item="${esc(i.id)}" value="${esc(answers()[i.id] ?? '')}" aria-label="${esc(`Odpowiedź ${i.label}`)}" ${t.presentation?.input_format === 'letter' ? '' : 'inputmode="numeric"'} autocomplete="off" maxlength="2" ${disabled()}></td>`).join('')}</tr></tbody></table></div>${isSubmitted() ? t.items.map(i => `<div class="compact-review"><strong>${esc(i.label)}.</strong>${feedback(i, t, true)}</div>`).join('') : ''}`;
  }

  function sourceForm(t) {
    return (t.presentation?.rows ?? []).map(row => {
      const item = t.items.find(i => i.id === row.item_id); if (!item) return '';
      const questionHtml = row.question_template ? content(row.question_template, t) : field(item, t, 'inline_text');
      return `<div class="source-text-item" id="source-${esc(item.id)}"${target('item', item.id)}><span class="table-item-label">${esc(row.label ?? item.label)}.</span><div class="source-text-prompt"><div>${content(row.statement, t, row.underlined_text)}</div>${row.required_word ? `<div class="required-word">(${esc(row.required_word)})</div>` : ''}<div class="source-question">${questionHtml}</div>${row.answer_line ? `<div>${esc(row.answer_line)}</div>` : ''}</div>${feedback(item, t)}</div>`;
    }).join('');
  }

  function question(i, t) {
    const value = answers()[i.id]; let input = '';
    if (i.response_type === 'single_choice') input = `<div class="choice-grid">${(i.option_ids ?? []).map(id => { const o = option(t, id) ?? {label: id, text: ''}; return `<label class="choice"${target('option', id)}><input type="radio" name="${esc(i.id)}" data-item="${esc(i.id)}" value="${esc(id)}" ${value === id ? 'checked' : ''} ${disabled()}><span class="choice-label">${esc(o.label)}</span><span class="choice-text">${esc(o.text)}</span></label>`; }).join('')}</div>`;
    else input = `<input class="item-input" type="text" data-item="${esc(i.id)}" value="${esc(value ?? '')}" aria-label="${esc(`Odpowiedź ${i.label}`)}" autocomplete="off" ${disabled()}>`;
    return `<div class="item" id="item-${esc(i.id)}"${target('item', i.id)}>${(t.blocks ?? []).filter(b => b.item_id === i.id).map(b => block(b, t)).join('')}${i.context ? `<div class="item-context">${content(i.context, t, i.underlined_text)}</div>` : ''}<div class="item-heading"><span class="item-label">${esc(i.label)}.</span><h3 class="item-prompt">${content(i.prompt, t, i.underlined_text)}</h3><span class="item-weight">${points(i.max_score_units)} pkt</span></div>${input}${feedback(i, t)}</div>`;
  }

  function taskBody(t) {
    const kind = layout(t), blocks = t.blocks ?? []; let body = '';
    t.items ??= [];
    if (kind === 'true_false_table') body = blocks.filter(b => b.type !== 'example').map(b => block(b, t)).join('') + trueFalseTable(t);
    else if (kind === 'token_table') body = tokenTable(t);
    else if (kind === 'matching_table') body = matchingTable(t);
    else if (kind === 'source_form') body = blocks.map(b => block(b, t)).join('') + sourceForm(t);
    else if (kind.startsWith('inline_')) {
      const bankHtml = kind === 'inline_bank' ? bank(t, t.presentation?.option_bank === 'table') : '';
      const textHtml = blocks.filter(b => !(t.presentation?.suppress_example_blocks && b.type === 'example')).map(b => block(b, t)).join('');
      body = t.presentation?.bank_position === 'after_text' ? textHtml + bankHtml : bankHtml + textHtml;
      const inText = new Set(blocks.flatMap(b => [...String(b.text ?? '').matchAll(/\{\{([^}]+)\}\}/gu)].map(m => m[1])));
      body += t.items.filter(i => !inText.has(i.id)).map(i => question(i, t)).join('');
      if (isSubmitted()) body += `<div class="inline-review">${t.items.filter(i => inText.has(i.id)).map(i => `<div class="compact-review"><strong>${esc(i.label)}.</strong>${feedback(i, t, true)}</div>`).join('')}</div>`;
    } else body = blocks.filter(b => !b.item_id).map(b => block(b, t)).join('') + t.items.map(i => question(i, t)).join('');
    return body;
  }

  function renderTask(t) {
    return `<article class="task-card" id="task-${esc(t.id)}"${target('task', t.id)}><header class="task-header"><div class="task-title-row"><span class="task-number">${esc(t.label)}</span><div><h2>${esc(t.title || `Zadanie ${t.label}`)}</h2><span class="task-points">Maksymalnie ${points(t.max_score_units)} pkt</span></div></div>${ctx.sourceLink(t.source_refs)}</header><div class="task-body"><p class="instruction">${esc(t.instruction)}</p>${ctx.taskAudio(t)}${taskBody(t)}</div></article>`;
  }

  return {field, content, block, bank, trueFalseTable, tokenTable, matchingTable, sourceForm, question, taskBody, renderTask};
}
