'use strict';
// Feedback from the app settings: messages waiting for an answer, the answer form and the answered ones.
const feedbackState = {data: null, filter: 'pending', sequence: 0, drafts: new Map()};

async function loadFeedback(button) {
  const sequence = ++feedbackState.sequence;
  $('feedback-note').textContent = 'Загрузка…';
  try {
    const data = await api('/api/feedback', undefined, {background: !button, buttons: button ? [button] : []});
    if (sequence !== feedbackState.sequence) return;
    if (data.available === false) throw Error(data.error || 'Данные недоступны.');
    feedbackState.data = data; renderFeedback();
  } catch (error) {
    if (sequence === feedbackState.sequence) $('feedback-note').textContent = error.message;
  }
}

function renderFeedback() {
  const data = feedbackState.data; if (!data) return;
  const waiting = data.items.filter(row => row.status === 'pending');
  const badge = $('nav-feedback-badge'); badge.hidden = !waiting.length; badge.textContent = waiting.length;
  $('feedback-time').textContent = date(data.checked_at);
  $('feedback-note').textContent = [data.complete ? '' : 'Список неполный.', monitorWarnings(data)].filter(Boolean).join(' ');
  const rows = data.items.filter(row => feedbackState.filter === 'all' || row.status === feedbackState.filter);
  const box = $('feedback-items');
  box.replaceChildren(...(rows.length ? rows.map(feedbackCard)
    : [element('p', feedbackState.filter === 'pending' ? 'Неотвеченных отзывов нет.' : 'Отзывов нет.', 'empty')]));
}

function feedbackCard(row) {
  const card = element('article', null, 'feedback-item'), head = element('div', null, 'feedback-head');
  const pending = row.status === 'pending';
  head.append(pill(pending ? 'warning' : 'passed', pending ? 'Ждёт ответа' : 'Отвечено'), element('span', date(row.created_at * 1000)),
    element('span', [row.app_version, row.device, row.os, row.locale].filter(Boolean).join(' · ')), element('span', 'Пользователь ' + row.owner));
  card.append(head, element('p', row.text, 'feedback-text'));
  if (!pending) {
    card.append(element('div', 'Ответ · ' + date(row.answered_at * 1000), 'muted'), element('p', row.answer, 'feedback-text feedback-answer'));
    return card;
  }
  const form = element('form', null, 'sync-triage'), input = element('textarea'), send = element('button', 'Ответить', 'primary');
  input.maxLength = 4000; input.rows = 3; input.required = true; input.placeholder = 'Ответ увидит пользователь в приложении';
  input.setAttribute('aria-label', 'Ответ на отзыв'); input.value = feedbackState.drafts.get(row.id) || '';
  input.oninput = () => feedbackState.drafts.set(row.id, input.value);
  send.type = 'submit';
  const line = element('div'); line.append(send); form.append(input, line);
  form.onsubmit = async event => {
    event.preventDefault();
    if (!input.value.trim()) return;
    try {
      const saved = await api('/api/feedback-answer', {owner: row.owner, id: row.id, answer: input.value}, {buttons: [send]});
      feedbackState.drafts.delete(row.id);
      // A list requested before the answer would show the message as pending again.
      feedbackState.sequence++;
      const current = feedbackState.data.items.find(item => item.id === row.id && item.owner === row.owner) || row;
      Object.assign(current, {status: 'answered', answer: saved.answer, answered_at: saved.answered_at});
      renderFeedback(); toast('Ответ сохранён', 'good');
    } catch (error) { toast('Не удалось сохранить ответ', 'bad', error.message); }
  };
  card.append(form);
  return card;
}

document.querySelectorAll('[data-feedback-filter]').forEach(button => button.onclick = () => {
  feedbackState.filter = button.dataset.feedbackFilter;
  document.querySelectorAll('[data-feedback-filter]').forEach(b => b.setAttribute('aria-pressed', String(b === button)));
  renderFeedback();
});
$('refresh-feedback').onclick = event => loadFeedback(event.currentTarget);
window.addEventListener('cloud-tab', event => { if (event.detail === 'feedback') loadFeedback(); });
// Loaded with the panel, not only with the section, so the badge shows waiting messages at once.
loadFeedback();
