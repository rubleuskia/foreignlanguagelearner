import {ExamAuth} from './auth.mjs';
import {ExamBackendClient} from './backend-client.mjs';
import {IndexedDbAttemptStore} from './indexeddb-store.mjs';
import {AttemptSync} from './sync.mjs';

const $ = id => document.getElementById(id);
const views = ['welcome', 'catalog', 'exam'];
let auth, api, exam, audio, snapshot, store, sync, sectionId, saving = Promise.resolve(), failed = false;
let answers = {}, serverOffsetMs = 0, checkingDeadline = false, nextDeadlineCheck = 0, conflict = null, validationFailure = null;
const show = id => views.forEach(view => { $(view).hidden = view !== id; });
const text = (tag, value, className) => { const element = document.createElement(tag); element.textContent = value ?? ''; if (className) element.className = className; return element; };
const button = (label, action) => { const element = text('button', label); element.type = 'button'; element.addEventListener('click', () => void run(action)); return element; };
const message = value => { $('status').textContent = value; };
async function run(action) { try { await action(); } catch (error) { message(error.message || 'Nie udało się wykonać operacji.'); } }
function currentSection() { return exam.sections.find(section => section.id === sectionId); }
function isSubmitted() { return snapshot.submitted_section_ids.includes(sectionId); }
function setSnapshot(value) { snapshot = value; if (value.server_time) serverOffsetMs = Date.parse(value.server_time) - Date.now(); }
function mergeDrafts() { return store.getPending().then(pending => { answers = {...snapshot.responses}; for (const op of pending) Object.assign(answers, op.body.responses ?? {}); }); }

async function save(patch) {
  const active = sync;
  saving = saving.then(() => active.enqueueUpdate(patch));
  await saving;
  if (sync !== active) return;
  message('Zapisywanie odpowiedzi…');
  if (failed) return;
  try { const result = await active.flush(); if (sync === active) { setSnapshot(result); message('Odpowiedzi zapisane.'); } }
  catch (error) { await saveError(error); }
}

async function retry() {
  await saving;
  try {
    setSnapshot(await sync.flush());
    failed = false; $('retry').hidden = true; await mergeDrafts(); renderExam(); message('Odpowiedzi zapisane.');
  } catch (error) { await saveError(error); }
}

async function saveError(error) {
  failed = true;
  $('submit').disabled = true;
  $('retry').hidden = false;
  const code = error?.payload?.error?.code;
  if (error?.status === 400 && error.changeId && ['INVALID_EXAM_RESPONSE', 'INVALID_EXAM_RESPONSE_OPTION', 'TOO_MANY_EXAM_TOKENS'].includes(code)) {
    await saving;
    const pending = await store.getPending();
    const first = pending[0];
    const ids = Object.keys(first?.body?.responses ?? {});
    if (first?.id === error.changeId && first.kind === 'update' && ids.length === 1) {
      const itemId = ids[0];
      if (Object.keys(first.body).every(key => key === 'responses') && pending.slice(1).some(operation => Object.hasOwn(operation.body.responses ?? {}, itemId))) {
        await store.discardSupersededRejection(error.changeId, itemId);
        failed = false;
        await retry();
        return;
      }
      validationFailure = {changeId: error.changeId, itemId};
      $('retry').hidden = true;
      message(code === 'TOO_MANY_EXAM_TOKENS' ? 'Wpisano zbyt wiele odpowiedzi. Popraw to pole; szkic pozostaje na tym urządzeniu.' : 'Popraw nieprawidłową odpowiedź; szkic pozostaje na tym urządzeniu.');
      return;
    }
  }
  if (error?.status === 409 && error.changeId) {
    try { await showConflict(error.changeId, await api.attempt(snapshot.id)); return; }
    catch { /* Keep the queue; offer an explicit retry when the server is unreachable. */ }
  }
  message(error?.status === 409 ? 'Wykryto konflikt. Odpowiedzi pozostają zapisane na tym urządzeniu.' : 'Nie udało się zapisać. Odpowiedzi pozostają na tym urządzeniu.');
}

async function showConflict(changeId, server) {
  $('tasks').querySelectorAll('input, textarea, select').forEach(input => { input.disabled = true; });
  await saving;
  const pending = await store.getPending();
  if (!pending.length || pending[0].id !== changeId) throw new Error('Zapis zmienił się w innej karcie.');
  const draft = {...snapshot.responses};
  for (const operation of pending) Object.assign(draft, operation.body.responses ?? {});
  const submitted = new Set(server.submitted_section_ids);
  const submittedItems = new Set(exam.sections.filter(section => submitted.has(section.id)).flatMap(section => section.tasks.flatMap(task => task.items.map(item => item.id))));
  const hasSubmittedChanges = pending.some(operation => Object.keys(operation.body.responses ?? {}).some(id => submittedItems.has(id)) ||
    (operation.body.progress && submitted.has(operation.body.progress.section_id ?? server.progress.section_id)));
  conflict = {changeId, server, draft, pending, takeover: server.active_device_id !== deviceId(), hasSubmittedChanges};
  $('local-draft').textContent = JSON.stringify(draft, null, 2);
  $('server-draft').textContent = JSON.stringify(server.responses, null, 2);
  $('use-local').disabled = hasSubmittedChanges;
  $('conflict-note').textContent = hasSubmittedChanges
    ? 'Nie można wysłać zmian do zakończonej części. Pobierz szkic lub wybierz wersję serwera.'
    : conflict.takeover ? 'Wysłanie lokalnych odpowiedzi przeniesie aktywną próbę na to urządzenie.' : 'Wysłanie lokalnych odpowiedzi może zastąpić odpowiedzi na serwerze.';
  $('retry').hidden = true; $('conflict').hidden = false;
  message('Wykryto konflikt. Wybierz sposób jego rozwiązania.');
}

function exportDraft() {
  if (!conflict) return;
  const payload = JSON.stringify({exam_id: snapshot.exam_id, revision: snapshot.revision, attempt_id: snapshot.id,
    responses: conflict.draft, pending_changes: conflict.pending}, null, 2);
  const url = URL.createObjectURL(new Blob([payload], {type: 'application/json'}));
  const link = document.createElement('a'); link.href = url; link.download = `${snapshot.exam_id}-szkic.json`; link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

async function resolveConflict(keepLocal) {
  if (!conflict) return;
  await saving;
  if (keepLocal && conflict.hasSubmittedChanges) throw new Error('Ta część jest już zakończona.');
  const prompt = keepLocal ? 'Wysłać lokalne odpowiedzi i zastąpić nimi wersję serwera?' : 'Usunąć niewysłane zmiany i użyć wersji serwera?';
  if (!window.confirm(prompt)) return;
  setSnapshot(await store.resolveConflict(conflict.changeId, conflict.server, {keepLocal, takeover: keepLocal && conflict.takeover}));
  conflict = null; $('conflict').hidden = true; failed = false;
  await mergeDrafts(); renderExam();
  if (keepLocal) await retry(); else message('Przywrócono wersję serwera.');
}

async function loadCatalog() {
  const [catalog, attempts] = await Promise.all([api.catalog(), api.attempts()]);
  $('catalog-list').replaceChildren(); $('attempt-list').replaceChildren();
  for (const entry of catalog.exams) {
    const card = text('article', '', 'card'); card.append(text('p', `${entry.level} · ${entry.audience}`), text('h3', entry.title));
    const modes = document.createElement('select'); modes.setAttribute('aria-label', 'Tryb próby');
    for (const [value, label] of [['training', 'Trening'], ['exam', 'Symulacja egzaminu']]) { const option = text('option', label); option.value = value; modes.append(option); }
    card.append(modes, button('Rozpocznij', async () => {
      const current = await api.createAttempt({attempt_id: crypto.randomUUID(), exam_id: entry.id, revision: entry.revision,
        mode: modes.value, device_id: deviceId(), section_ids: entry.interactive_section_ids});
      await openAttempt(current);
    })); $('catalog-list').append(card);
  }
  if (!catalog.exams.length) $('catalog-list').append(text('p', 'Brak dostępnych egzaminów.'));
  for (const row of attempts.attempts) {
    const card = text('article', '', 'card'); card.append(text('h3', row.exam_id), text('p', `${row.mode === 'exam' ? 'Egzamin' : 'Trening'} · ${row.state}`), button('Otwórz próbę', () => openAttempt(row)));
    $('attempt-list').append(card);
  }
  if (!attempts.attempts.length) $('attempt-list').append(text('p', 'Nie masz jeszcze zapisanych prób.'));
  show('catalog');
}

function deviceId() {
  // An opaque device identifier, not an access token; retained for conflict detection.
  let value = localStorage.getItem('exam-device-id');
  if (!value) { value = crypto.randomUUID(); localStorage.setItem('exam-device-id', value); }
  return value;
}

async function openAttempt(row) {
  await saving;
  if (sync?.running) { try { await sync.running; } catch {} }
  const response = await api.package(row.exam_id, row.revision);
  exam = response.exam; audio = response.audio;
  store?.close();
  store = await IndexedDbAttemptStore.open(auth.owner, row.id);
  setSnapshot(await store.initialize(row));
  if (row.server_time) serverOffsetMs = Date.parse(row.server_time) - Date.now();
  sync = new AttemptSync({api, storage: store, attemptId: row.id, deviceId: deviceId()});
  failed = false; conflict = null; validationFailure = null; $('retry').hidden = true; $('conflict').hidden = true; saving = Promise.resolve();
  await mergeDrafts(); sectionId = snapshot.progress.section_id; renderExam(); show('exam');
}

function inputFor(item, task) {
  const wrapper = text('div', '', 'item');
  const selected = answers[item.id];
  if (item.prompt) wrapper.append(text('p', `${item.label ?? ''}. ${item.prompt}`));
  const disabled = isSubmitted();
  const saveValue = value => {
    answers[item.id] = value;
    if (validationFailure?.itemId === item.id) {
      const rejected = validationFailure;
      validationFailure = null;
      saving = saving.then(async () => {
        try { await store.replaceRejectedAnswer(rejected.changeId, item.id, value, crypto.randomUUID()); }
        catch { await sync.enqueueUpdate({responses: {[item.id]: value}}); }
      });
      void run(async () => { await saving; failed = false; await retry(); });
    } else void run(() => save({responses: {[item.id]: value}}));
  };
  if (item.response_type === 'single_choice' || item.response_type === 'multi_choice') {
    for (const id of item.option_ids ?? []) {
      const option = (task.options ?? []).find(value => value.id === id); if (!option) continue;
      const label = text('label', '', 'option'), input = document.createElement('input');
      input.type = item.response_type === 'single_choice' ? 'radio' : 'checkbox'; input.name = item.id; input.value = id; input.disabled = disabled;
      input.checked = Array.isArray(selected) ? selected.includes(id) : selected === id;
      input.addEventListener('change', () => {
        if (input.type === 'radio') saveValue(id);
        else { const values = new Set(Array.isArray(answers[item.id]) ? answers[item.id] : []); input.checked ? values.add(id) : values.delete(id); saveValue([...values]); }
      });
      label.append(input, document.createTextNode(` ${option.label ?? ''} ${option.text ?? ''}`)); wrapper.append(label);
    }
  } else {
    const input = document.createElement('input'); input.type = 'text'; input.value = typeof selected === 'string' ? selected : ''; input.disabled = disabled;
    input.autocomplete = 'off'; input.setAttribute('aria-label', `Odpowiedź ${item.label ?? ''}`); input.addEventListener('input', () => saveValue(input.value)); wrapper.append(input);
  }
  return wrapper;
}

function safeMedia(value) {
  try { const url = new URL(value); return url.protocol === 'https:' ? url.href : null; } catch { return null; }
}

function sourceLink(reference, label = 'Otwórz stronę oryginału ↗') {
  const source = exam.sources.find(value => value.id === reference?.source_id);
  const url = safeMedia(source?.download_url);
  if (!url) return null;
  const anchor = text('a', label, 'source');
  anchor.href = reference?.page ? `${url}#page=${Number(reference.page)}` : url;
  anchor.target = '_blank'; anchor.rel = 'noopener noreferrer';
  return anchor;
}

function renderExam() {
  $('exam-title').textContent = exam.title; $('exam-meta').textContent = `${exam.level} · ${snapshot.mode === 'exam' ? 'EGZAMIN' : 'TRENING'}`;
  $('section-nav').replaceChildren();
  for (const section of exam.sections.filter(value => snapshot.section_ids.includes(value.id))) {
    const item = button(section.title, async () => { if (section.id === sectionId) return; if (!snapshot.submitted_section_ids.includes(section.id)) { await save({progress: {section_id: section.id}}); if (failed) return; } sectionId = section.id; renderExam(); });
    if (section.id === sectionId) item.setAttribute('aria-current', 'page'); $('section-nav').append(item);
  }
  const current = currentSection(); $('tasks').replaceChildren();
  for (const task of current.tasks) {
    const card = text('article', '', 'task'); card.append(text('h2', task.title || `Zadanie ${task.label ?? ''}`), text('p', task.instruction));
    const embedded = new Set();
    for (const block of task.blocks ?? []) if (block.text) {
      const content = text('div', '', 'reading-block');
      let end = 0;
      for (const match of block.text.matchAll(/\{\{([^}]+)\}\}/gu)) {
        content.append(document.createTextNode(block.text.slice(end, match.index)));
        const item = (task.items ?? []).find(value => value.id === match[1]);
        if (item) { content.append(inputFor(item, task)); embedded.add(item.id); }
        else content.append(document.createTextNode(match[0]));
        end = match.index + match[0].length;
      }
      content.append(document.createTextNode(block.text.slice(end)));
      if (block.type === 'example' && block.answer !== undefined) content.append(text('p', `Przykład: ${block.answer}`));
      if (block.type === 'image') { const link = sourceLink((block.source_refs ?? []).find(ref => ref.source_id === 'paper'), 'Zobacz ilustrację w oryginale ↗'); if (link) content.append(link); }
      card.append(content);
    }
    if (task.presentation?.rows?.length) {
      const table = document.createElement('table'); table.className = 'source-table';
      for (const row of task.presentation.rows) {
        const tr = document.createElement('tr');
        for (const value of [row.label, row.left ?? row.statement, row.right_label, row.right]) if (value !== undefined) tr.append(text('td', String(value)));
        table.append(tr);
      }
      card.append(table);
    }
    if (sectionId === 'listening' && snapshot.mode === 'training') {
      const occurrence = (audio?.tasks ?? []).find(value => String(value.task_label) === String(task.label));
      const ranges = occurrence?.occurrences?.filter(value => Number.isFinite(value.start_ms) && Number.isFinite(value.end_ms)) ?? [];
      if (ranges.length) card.append(button('Odtwórz nagranie zadania', async () => {
        const player = $('audio').querySelector('audio'); if (!player) throw new Error('Nagranie jest niedostępne.');
        player.currentTime = Math.min(...ranges.map(range => range.start_ms)) / 1000;
        player.dataset.end = String(Math.max(...ranges.map(range => range.end_ms)) / 1000);
        await player.play();
      }));
    }
    for (const item of task.items ?? []) if (!embedded.has(item.id)) card.append(inputFor(item, task));
    $('tasks').append(card);
  }
  const link = sourceLink({source_id: 'paper'}, 'Otwórz oryginalny arkusz ↗'); if (link) $('tasks').prepend(link);
  const result = snapshot.result?.sections?.find(value => value.section_id === sectionId);
  $('result').textContent = result ? (result.status === 'pending' ? `Wynik częściowy: ${result.objective_score_units / 100} pkt. Ocena oczekuje na sprawdzenie.` : `Wynik: ${result.score_units / 100} / ${result.max_score_units / 100} pkt`) : '';
  $('submit').disabled = isSubmitted() || failed; renderAudio(); updateDeadline();
}

function renderAudio() {
  $('audio').querySelector('audio')?.pause();
  $('audio').replaceChildren();
  if (sectionId !== 'listening') return;
  const url = safeMedia(exam.sources.find(source => source.id === 'audio')?.download_url); if (!url) return;
  const player = document.createElement('audio'); player.src = url; player.preload = 'metadata'; player.controls = snapshot.mode === 'training';
  player.addEventListener('loadedmetadata', () => { player.currentTime = Math.min(snapshot.progress.audio_cursor_ms / 1000, player.duration || 0); });
  let lastSaved = 0, lastRefresh = 0, refreshing = false, wasPlaying = false;
  player.addEventListener('play', () => { wasPlaying = true; });
  player.addEventListener('pause', () => { if (!player.error) wasPlaying = false; });
  player.addEventListener('error', () => void run(async () => {
    if (refreshing || Date.now() - lastRefresh < 60000) throw new Error('Nie udało się odtworzyć nagrania.');
    refreshing = true;
    lastRefresh = Date.now();
    try {
      const position = player.currentTime || snapshot.progress.audio_cursor_ms / 1000;
      const fresh = await api.download(exam.id, exam.revision, 'audio');
      const next = safeMedia(fresh.download_url); if (!next) throw new Error('Nieprawidłowy adres nagrania.');
      player.src = next;
      player.addEventListener('loadedmetadata', () => { player.currentTime = Math.min(position, player.duration || 0); if (wasPlaying) void player.play(); }, {once: true});
    } finally { refreshing = false; }
  }));
  player.addEventListener('timeupdate', () => {
    if (player.dataset.end && player.currentTime >= Number(player.dataset.end)) { delete player.dataset.end; player.pause(); }
    if (Date.now() - lastSaved > 5000) { lastSaved = Date.now(); const cursor = Math.min(Math.round(player.currentTime * 1000), audio?.source?.duration_ms ?? Infinity); void run(() => save({progress: {audio_cursor_ms: cursor}})); }
  });
  $('audio').append(player);
  if (snapshot.mode === 'exam') $('audio').append(button('Rozpocznij / kontynuuj nagranie', async () => { if (snapshot.progress.audio_cursor_ms >= (audio?.source?.duration_ms ?? Infinity)) throw new Error('Nagranie zostało już odtworzone.'); await player.play(); }));
}

function updateDeadline() {
  if (!snapshot || !sectionId || $('exam').hidden) return;
  const deadline = snapshot.section_deadlines?.[sectionId];
  const remaining = deadline ? Math.max(0, Math.ceil((Date.parse(deadline) - (Date.now() + serverOffsetMs)) / 1000)) : null;
  $('deadline').textContent = deadline && !isSubmitted() ? `Pozostały czas: ${remaining} s` : '';
  if (remaining === 0 && !isSubmitted() && !checkingDeadline && Date.now() >= nextDeadlineCheck) {
    checkingDeadline = true;
    nextDeadlineCheck = Date.now() + 10000;
    void run(async () => {
      try {
        const latest = await api.attempt(snapshot.id);
        const pending = await store.getPending();
        if (pending.length) { failed = true; $('submit').disabled = true; await showConflict(pending[0].id, latest); return; }
        setSnapshot(await store.initialize(latest)); await mergeDrafts(); renderExam();
      } finally { checkingDeadline = false; }
    });
  }
}

async function submit() {
  await saving;
  if (failed) throw new Error('Najpierw zapisz oczekujące odpowiedzi.');
  await sync.enqueueSubmit(sectionId);
  try { setSnapshot(await sync.flush()); await mergeDrafts(); renderExam(); }
  catch (error) { await saveError(error); }
}

async function start() {
  const response = await fetch('./config.json', {cache: 'no-store'}); if (!response.ok) throw new Error('Konfiguracja strony jest niedostępna.');
  const config = await response.json();
  auth = new ExamAuth({domain: config.cognitoDomain, clientId: config.clientId, redirectUri: config.redirectUri});
  await auth.completeCallback();
  $('signin').addEventListener('click', () => void run(() => auth.signIn()));
  $('signout').addEventListener('click', () => { store?.close(); auth.signOut(); });
  $('back').addEventListener('click', () => void run(async () => { await saving; if (sync?.running) { try { await sync.running; } catch {} } $('audio').querySelector('audio')?.pause(); await loadCatalog(); })); $('submit').addEventListener('click', () => void run(submit)); $('retry').addEventListener('click', () => void run(retry));
  $('export-draft').addEventListener('click', exportDraft); $('use-server').addEventListener('click', () => void run(() => resolveConflict(false))); $('use-local').addEventListener('click', () => void run(() => resolveConflict(true)));
  if (!auth.owner) { show('welcome'); return; }
  api = new ExamBackendClient({baseURL: config.apiBase, accessToken: () => auth.accessToken()});
  $('signout').hidden = false; await loadCatalog(); setInterval(updateDeadline, 1000);
}
void run(start);
