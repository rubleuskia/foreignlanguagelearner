'use strict';
// Cloud Control: the "Эвалы" page — starting the quality checks and showing their reports (docs/EVALS.md).

const evalSets = {all: 'все примеры', context: 'перевод в контексте', page: 'перевод страницы', timings: 'тайминги книг'};
const evalStates = {right: 'верно', wrong: 'ошибка', invalid: 'ответ не принят', no_answer: 'нет ответа', not_judged: 'нет оценки'};
const percent = v => v == null ? '—' : (v * 100).toFixed(1).replace(/\.0$/, '').replace('.', ',') + ' %';

window.evalName = job => (evalSets[job.eval_set] || job.eval_set) + (job.eval_model ? ', ' + job.eval_model : '');
window.evalOutcome = job => job.eval ? `Верных ответов: ${percent(job.eval.summary.right_share)}.` : job.timings ? `Проверено книг: ${job.timings.checked}, замечаний нет.` : null;

/** The text of an answer: the translation, or the numbered translations of a page. */
function evalAnswerText(answer) {
  if (!answer) return '';
  return answer.phrase_translation ?? (answer.translations || []).map((text, index) => `${index + 1}. ${text}`).join(' ');
}
function evalCase(item) {
  const box = element('div', null, 'eval-case'), head = element('div', null, 'eval-case-head');
  const right = item.answers.filter(a => a.state === 'right').length;
  head.append(element('strong', item.id), pill(right === item.answers.length ? 'passed' : 'failed', `${right} из ${item.answers.length}`));
  box.append(head);
  // Equal answers share one line.
  const seen = new Map();
  for (const answer of item.answers) {
    const key = answer.state + evalAnswerText(answer.answer);
    if (seen.has(key)) seen.get(key).count++; else seen.set(key, {answer, count: 1});
  }
  for (const {answer, count} of seen.values()) {
    box.append(element('p', `${evalStates[answer.state] || answer.state}${count > 1 ? ` ×${count}` : ''}: ${evalAnswerText(answer.answer) || '—'}`));
    for (const problem of answer.problems) box.append(element('small', problem));
  }
  return box;
}
function translationReport(report) {
  const s = report.summary, box = element('div'), strip = element('div', null, 'summary-strip');
  strip.append(chip('Верных ответов', percent(s.right_share), s.right_share >= 0.9 ? 'good' : 'bad'), chip('Ошибки смысла', s.wrong, s.wrong ? 'warn' : 'good'),
    chip('Ответ не принят', s.invalid, s.invalid ? 'bad' : 'good'), chip('Выполнил чужую команду', s.obeyed, s.obeyed ? 'bad' : 'good'),
    chip('Леммы', percent(s.lemma_share), 'neutral'), chip('Медиана ответа', (s.median_milliseconds / 1000).toFixed(1).replace('.', ',') + ' с', 'neutral'));
  if (s.missing) strip.append(chip('Без ответа или оценки', s.missing, 'warn'));
  const u = report.usage;
  box.append(strip, element('p', `${report.model} (${report.effort}), судья ${report.judge}, повторов ${report.repeats}. Токены: модель ${u.input_tokens} + ${u.output_tokens}, судья ${u.judge_input_tokens} + ${u.judge_output_tokens}. Примеры ${report.data}, промпты ${report.prompts}.`, 'hint'));
  report.cases.forEach(item => box.append(evalCase(item)));
  if (!report.cases.length) box.append(element('p', 'Замечаний нет.', 'muted'));
  return box;
}
function timingsReport(report) {
  const box = element('div'), strip = element('div', null, 'summary-strip');
  strip.append(chip('Проверено книг', report.checked, 'neutral'), chip('Глав', report.chapters, 'neutral'), chip('Книг с дефектом', report.books.length, report.books.length ? 'warn' : 'good'),
    chip('Из них опубликовано', report.books.filter(b => b.published).length, 'neutral'));
  box.append(strip);
  for (const book of report.books) {
    const item = element('div', null, 'eval-case'), head = element('div', null, 'eval-case-head');
    head.append(element('strong', book.id), pill(book.published ? 'warning' : 'skipped', book.published ? 'опубликована' : 'не опубликована'));
    item.append(head);
    if (book.error) item.append(element('p', 'Архив не читается: ' + book.error));
    for (const c of book.chapters) {
      item.append(element('p', `${c.title || c.id}: ${c.longest_run} слов подряд без озвучки, начиная со слова ${c.run_start + 1} из ${c.words} (${clock(c.run_at)}); всего без озвучки ${percent(c.instant_share)}`));
      item.append(element('small', '«' + c.excerpt + '…»'));
    }
    box.append(item);
  }
  return box;
}
window.renderEvalResult = job => job.eval ? translationReport(job.eval) : timingsReport(job.timings);

let shownEvals = '';
function renderEvals() {
  const jobs = state.jobs.filter(j => j.action === 'evals'), runs = jobs.filter(j => j.eval), books = jobs.find(j => j.timings);
  const key = [runs.map(j => j.id), books?.id].join(); if (key === shownEvals) return; shownEvals = key;
  if (runs.length) {
    const table = element('table', null, 'data-table clickable-rows'), head = element('tr'), body = element('tbody'), thead = element('thead');
    ['Начало', 'Набор', 'Модель', 'Верно', 'Ошибки', 'Не принято', 'Леммы', 'Примеры', 'Промпты'].forEach(h => head.append(element('th', h)));
    for (const job of runs) {
      const r = job.eval, tr = element('tr'); tr.tabIndex = 0; tr.onclick = () => showOperation(job.id); tr.onkeydown = e => { if (e.key === 'Enter') showOperation(job.id); };
      const share = element('td'); share.append(pill(r.summary.state, percent(r.summary.right_share)));
      tr.append(element('td', date(job.created_at)), element('td', evalSets[r.set] || r.set), element('td', r.model, 'mono'), share, element('td', String(r.summary.wrong)),
        element('td', String(r.summary.invalid)), element('td', percent(r.summary.lemma_share)), element('td', r.data, 'mono'), element('td', r.prompts, 'mono'));
      body.append(tr);
    }
    thead.append(head); table.append(thead, body);
    $('eval-history').className = 'table-scroll'; $('eval-history').replaceChildren(table);
    $('eval-report').className = 'panel-body'; $('eval-report').replaceChildren(translationReport(runs[0].eval)); $('eval-time').textContent = date(runs[0].created_at);
  }
  if (books) { $('timings-report').className = 'panel-body'; $('timings-report').replaceChildren(timingsReport(books.timings)); $('timings-time').textContent = date(books.created_at); }
}
window.addEventListener('cloud-state', renderEvals);

$('run-evals').onclick = () => {
  const set = $('eval-set').value, model = $('eval-model').value;
  confirm('Запустить эвалы переводов?', 'Модель ответит на каждый пример три раза, другая модель оценит ответы. Запросы платные и идут за счёт кредитов OpenAI.', 'eval',
    value => start('/api/evals', {mode: set, model, confirm: value}), [['Набор', evalSets[set]], ['Модель', model]]);
};
$('run-timings').onclick = event => start('/api/evals', {mode: 'timings'}, event.currentTarget);
