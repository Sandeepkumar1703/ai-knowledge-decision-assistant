const app = document.querySelector('#app');

function escapeHtml(value) {
  const element = document.createElement('div');
  element.textContent = value == null ? '' : String(value);
  return element.innerHTML;
}

async function api(path, options = {}) {
  const headers = { ...(options.headers || {}) };
  const token = localStorage.getItem('adminToken');
  if (token) headers.Authorization = 'Bearer ' + token;
  if (!(options.body instanceof FormData)) headers['Content-Type'] = 'application/json';
  const response = await fetch(path, { ...options, headers });
  const data = await response.json().catch(() => ({}));
  return { ok: response.ok, status: response.status, data };
}

async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch (_) {
    const area = document.createElement('textarea');
    area.value = text;
    document.body.appendChild(area);
    area.select();
    const copied = document.execCommand('copy');
    area.remove();
    return copied;
  }
}

function auth(registering = false) {
  app.innerHTML = `<section class="auth-shell"><div class="auth panel"><div class="brand-mark">AI</div><h1>${registering ? 'Create an organization account' : 'Knowledge Assistant'}</h1><p class="muted">${registering ? 'Register your organization to manage its assistant.' : 'Sign in to manage your assistant.'}</p><div id="authError" class="error" role="alert" hidden></div><div id="orgNameField"${registering ? '' : ' hidden'}><label for="orgName">Organization name</label><input id="orgName" autocomplete="organization" placeholder="Enter your organization name"></div><label for="email">Email</label><input id="email" type="email" autocomplete="email" placeholder="name@organization.com"><label for="password">Password</label><input id="password" type="password" autocomplete="${registering ? 'new-password' : 'current-password'}" placeholder="${registering ? 'Create a password' : 'Enter your password'}"><div class="auth-actions">${registering ? '<button id="registerBtn" type="button">Register</button><button id="loginModeBtn" class="secondary" type="button">Log in</button>' : '<button id="loginBtn" type="button">Log in</button><button id="registerModeBtn" class="secondary" type="button">Register</button>'}</div></div></section>`;
  if (registering) {
    document.querySelector('#registerBtn').addEventListener('click', register);
    document.querySelector('#loginModeBtn').addEventListener('click', () => auth());
  } else {
    document.querySelector('#loginBtn').addEventListener('click', login);
    document.querySelector('#registerModeBtn').addEventListener('click', () => auth(true));
  }
}

function authError(message) {
  const error = document.querySelector('#authError');
  error.textContent = message;
  error.hidden = false;
}

async function login() {
  const email = document.querySelector('#email').value.trim();
  const password = document.querySelector('#password').value;
  if (!email || !password) return authError('Enter both your email and password.');
  const response = await api('/api/auth/login', { method: 'POST', body: JSON.stringify({ email, password }) });
  if (!response.ok) return authError(response.status === 401 ? 'Wrong email or password.' : (response.data.detail || 'Unable to log in.'));
  localStorage.setItem('adminToken', response.data.accessToken);
  dashboard();
}

async function register() {
  const orgName = document.querySelector('#orgName').value.trim();
  const email = document.querySelector('#email').value.trim();
  const password = document.querySelector('#password').value;
  if (!orgName) return authError('Organization name is required.');
  if (!email) return authError('Email is required.');
  if (password.length < 8) return authError('Password must be at least 8 characters.');
  const response = await api('/api/auth/register', { method: 'POST', body: JSON.stringify({ orgName, email, password }) });
  if (!response.ok) {
    if (response.status === 409) return authError('That email is already registered. Try logging in.');
    return authError(response.data.detail || 'Unable to register. Check the entered details.');
  }
  localStorage.setItem('adminToken', response.data.accessToken);
  dashboard();
}

let dashboardView = 'knowledge';

async function dashboard() {
  const orgResponse = await api('/api/org/me');
  if (!orgResponse.ok) {
    localStorage.removeItem('adminToken');
    auth();
    return;
  }

  app.innerHTML = `<div class="layout"><aside class="sidebar"><div><div class="brand"><span class="brand-mark small">AI</span><span>Knowledge Assistant</span></div><div class="org-name">${escapeHtml(orgResponse.data.name)}</div></div><nav aria-label="Dashboard sections"><button class="nav-button ${dashboardView === 'knowledge' ? 'active' : ''}" data-view="knowledge">Knowledge Base</button><button class="nav-button ${dashboardView === 'assistant' ? 'active' : ''}" data-view="assistant">Assistant</button><button class="nav-button ${dashboardView === 'usage' ? 'active' : ''}" data-view="usage">Usage</button></nav><button id="logoutBtn" class="logout-button">Log out</button></aside><main class="content"><div id="viewError" class="error" role="alert" hidden></div><section id="dashboardView"></section></main></div>`;
  document.querySelectorAll('.nav-button').forEach(button => button.addEventListener('click', () => {
    dashboardView = button.dataset.view;
    document.querySelectorAll('.nav-button').forEach(item => item.classList.toggle('active', item === button));
    renderDashboardView();
  }));
  document.querySelector('#logoutBtn').addEventListener('click', () => {
    localStorage.removeItem('adminToken');
    auth();
  });
  renderDashboardView();
}

function viewError(message) {
  const element = document.querySelector('#viewError');
  if (!element) return;
  element.textContent = message;
  element.hidden = false;
}

async function renderDashboardView() {
  if (dashboardView === 'knowledge') return renderKnowledge();
  if (dashboardView === 'assistant') return renderAssistant();
  return renderUsage();
}

async function renderKnowledge() {
  const view = document.querySelector('#dashboardView');
  view.innerHTML = `<div class="view-heading"><div><p class="eyebrow">KNOWLEDGE BASE</p><h1>Documents</h1></div><button id="refreshDocs" class="icon-button secondary">Refresh</button></div><div class="limits"><strong>Upload limits</strong><span>10 PDFs maximum</span><span>20 pages per PDF</span><span>10 MB per PDF</span></div><div class="panel upload-panel"><div><strong>Add a PDF</strong><p class="muted">Text-based PDF only. Scanned documents are not supported.</p></div><div class="upload-controls"><input id="pdfFile" type="file" accept="application/pdf,.pdf"><button id="uploadBtn" type="button">Upload PDF</button></div><div id="uploadStatus" class="status-line" aria-live="polite"></div></div><div class="panel table-panel"><div id="documentTable"></div></div>`;
  document.querySelector('#refreshDocs').addEventListener('click', loadDocuments);
  document.querySelector('#uploadBtn').addEventListener('click', uploadDocument);
  loadDocuments();
}

async function loadDocuments() {
  const table = document.querySelector('#documentTable');
  if (!table) return;
  table.innerHTML = '<p class="muted">Loading documents…</p>'; 
  const response = await api('/api/documents');
  if (!response.ok) return viewError(response.data.detail || 'Unable to load documents.');
  if (!response.data.length) {
    table.innerHTML = '<p class="empty-state">No documents uploaded yet.</p>'; 
    return;
  }
  table.innerHTML = `<div class="table-wrap"><table class="table"><thead><tr><th>Filename</th><th>Pages</th><th>Size</th><th>Uploaded</th><th>Status</th><th><span class="sr-only">Actions</span></th></tr></thead><tbody>${response.data.map(document => `<tr><td>${escapeHtml(document.filename)}</td><td>${document.pages || '—'}</td><td>${formatBytes(document.size)}</td><td>${formatDate(document.uploadedAt)}</td><td><span class="status ${escapeHtml(document.status)}">${escapeHtml(document.status)}</span>${document.failureReason ? `<div class="failure-detail">${escapeHtml(document.failureReason)}</div>` : ''}</td><td><button class="danger delete-doc" data-id="${document.id}">Delete</button></td></tr>`).join('')}</tbody></table></div>`;
  document.querySelectorAll('.delete-doc').forEach(button => button.addEventListener('click', () => deleteDocument(button.dataset.id)));
}

function formatBytes(bytes) {
  if (!bytes) return '0 KB';
  if (bytes < 1024 * 1024) return Math.max(1, Math.round(bytes / 1024)) + ' KB';
  return (bytes / (1024 * 1024)).toFixed(1) + ' MB';
}

function formatDate(value) {
  if (!value) return '—';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? '—' : date.toLocaleString();
}

async function uploadDocument() {
  const input = document.querySelector('#pdfFile');
  const status = document.querySelector('#uploadStatus');
  const button = document.querySelector('#uploadBtn');
  if (!input.files.length) {
    status.className = 'status-line error-text';
    status.textContent = 'Choose a PDF file first.';
    return;
  }
  const file = input.files[0];
  if (!file.name.toLowerCase().endsWith('.pdf')) {
    status.className = 'status-line error-text';
    status.textContent = 'Only PDF files are accepted.';
    return;
  }
  if (file.size > 10 * 1024 * 1024) {
    status.className = 'status-line error-text';
    status.textContent = 'The PDF exceeds the 10 MB limit.';
    return;
  }
  button.disabled = true;
  button.textContent = 'Uploading…';
  status.className = 'status-line';
  status.textContent = 'Processing PDF and updating the knowledge base…';
  const form = new FormData();
  form.append('file', file);
  const response = await fetch('/api/documents', { method: 'POST', headers: { Authorization: 'Bearer ' + localStorage.getItem('adminToken') }, body: form });
  const data = await response.json().catch(() => ({}));
  button.disabled = false;
  button.textContent = 'Upload PDF';
  if (!response.ok) {
    status.className = 'status-line error-text';
    status.textContent = data.detail || 'Document processing failed. Upload was not completed.';
  } else {
    status.className = 'status-line success-text';
    status.textContent = 'PDF uploaded and ready.';
  }
  input.value = '';
  loadDocuments();
}

async function deleteDocument(id) {
  if (!confirm('Delete this PDF and remove all of its indexed content?')) return;
  const response = await api('/api/documents/' + id, { method: 'DELETE' });
  if (!response.ok) viewError(response.data.detail || 'Unable to delete document.');
  loadDocuments();
}

async function renderAssistant() {
  const view = document.querySelector('#dashboardView');
  view.innerHTML = '<p class="muted">Loading assistant…</p>'; 
  const response = await api('/api/assistant');
  const embed = await api('/api/assistant/embed-code');
  if (!response.ok) return viewError(response.data.detail || 'Unable to load assistant.');
  if (!embed.ok) return viewError(embed.data.detail || 'Unable to load embed code.');
  const publicUrl = location.origin + '/a/' + encodeURIComponent(response.data.publicToken);
  const iframeCode = embed.data.iframe;
  const fullWidthIframeCode = embed.data.fullWidthIframe;
  view.innerHTML = `<div class="view-heading"><div><p class="eyebrow">ASSISTANT</p><h1>Public assistant</h1></div></div><div class="panel"><label for="assistantUrl">Assistant URL</label><div class="copy-row"><input id="assistantUrl" readonly value="${publicUrl}"><button id="copyUrl" class="secondary" type="button">Copy URL</button></div><button id="regenerate" class="danger-button" type="button">Regenerate token</button><p class="warning">Regenerating invalidates the old assistant URL and embed code immediately.</p></div><div class="panel"><label for="embedCode">Chat widget iframe embed code</label><p class="muted">A compact widget that stays at or below 480px wide.</p><textarea id="embedCode" class="code-box" readonly rows="5" wrap="soft">${escapeHtml(iframeCode)}</textarea><button id="copyEmbed" class="secondary" type="button">Copy embed code</button></div><div class="panel"><label for="fullWidthEmbedCode">Full width iframe embed code</label><p class="muted">Fills the available width for an inline assistant panel.</p><textarea id="fullWidthEmbedCode" class="code-box" readonly rows="5" wrap="soft">${escapeHtml(fullWidthIframeCode)}</textarea><button id="copyFullWidthEmbed" class="secondary" type="button">Copy full width code</button></div>`;
  document.querySelector('#copyUrl').addEventListener('click', async () => {
    const copied = await copyText(publicUrl);
    document.querySelector('#copyUrl').textContent = copied ? 'Copied' : 'Copy failed';
  });
  document.querySelector('#copyEmbed').addEventListener('click', async () => {
    const copied = await copyText(iframeCode);
    document.querySelector('#copyEmbed').textContent = copied ? 'Copied' : 'Copy failed';
  });
  document.querySelector('#copyFullWidthEmbed').addEventListener('click', async () => {
    const copied = await copyText(fullWidthIframeCode);
    document.querySelector('#copyFullWidthEmbed').textContent = copied ? 'Copied' : 'Copy failed';
  });
  document.querySelector('#regenerate').addEventListener('click', async () => {
    if (!confirm('Regenerate the assistant token? The old URL and embed code will stop working immediately.')) return;
    const regenerated = await api('/api/assistant/regenerate', { method: 'POST' });
    if (!regenerated.ok) viewError(regenerated.data.detail || 'Unable to regenerate token.');
    else renderAssistant();
  });
}

async function renderUsage() {
  const view = document.querySelector('#dashboardView');
  view.innerHTML = '<p class="muted">Loading usage…</p>'; 
  const response = await api('/api/usage');
  if (!response.ok) return viewError(response.data.detail || 'Unable to load usage.');
  view.innerHTML = `<div class="view-heading"><div><p class="eyebrow">USAGE</p><h1>Assistant activity</h1></div></div><div class="usage-grid"><div class="stat panel"><strong>${response.data.asked || 0}</strong><span>Questions asked</span></div><div class="stat panel"><strong>${response.data.answered || 0}</strong><span>Answered</span></div><div class="stat panel"><strong>${response.data.unableToAnswer || 0}</strong><span>Unable to answer</span></div><div class="stat panel"><strong>${response.data.needsHumanReview || 0}</strong><span>Needs human review</span></div></div>`;
}

if (localStorage.getItem('adminToken')) dashboard();
else auth();
