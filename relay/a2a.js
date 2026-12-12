'use strict';

// relay/a2a.js — Lapisan A2A (Agent2Agent) v1.0.1 untuk Suki Relay.
//
// A2A adalah jalur TAMBAHAN (HTTP JSON-RPC 2.0 + SSE) di samping WebSocket
// yang sudah ada, di port 8787 yang sama — tanpa port baru, tanpa proses
// baru. Relay hanya menjadi transport + registry kartu agen; tiap agen tetap
// "berpikir" lewat askBrain-nya sendiri (peer-to-peer, TANPA central brain).
// Mekanisme lama (chat/chat_all/handoff/SOP/gotong-royong/bounty) TIDAK diubah.
//
// Basis: prototipe standalone a2a-core.js (ditulis agy, semua tes lolos:
// a2a-core 12/12, cards 13/13, client Node 14/14) + wiring Suki di bawah
// (createSukiA2aHandler): kartu agen dari agents.json/rules.json, executor
// askBrain (streaming Dahono), persistensi task ke db.js, dan ETag card.
// Patokan normatif: A2A v1.0.1 / a2a.proto (binding JSONRPC). JANGAN pakai
// tutorial v0.2/v0.3 (method message/send, state lowercase sudah usang).
//
// Toggle: endpoint A2A hidup hanya bila server.js mengaktifkannya
// (env A2A_ENABLED=true; default MATI — WS tetap jalur utama).
// Auth: TIDAK ada di v1 (batas kepercayaan sama dengan WebSocket hari ini).
// Dedupe SendMessage berdasarkan messageId BELUM diimplementasikan di v1
// (spec: MAY) — a2a_messages memakai messageId sebagai PRIMARY KEY sehingga
// pesan yang sama tidak tersimpan ganda di database.
// Batasan v1 (jujur): CancelTask tidak menghentikan panggilan model yang
// sedang berjalan; push notification tidak didukung (-32003); extended
// agent card tidak dikonfigurasi (-32007).
'use strict';

const crypto = require('crypto');

// Daftar state lifecycle Task sesuai a2a.proto (SCREAMING_SNAKE_CASE)
const TASK_STATES = Object.freeze({
  UNSPECIFIED: 'TASK_STATE_UNSPECIFIED',
  SUBMITTED: 'TASK_STATE_SUBMITTED',
  WORKING: 'TASK_STATE_WORKING',
  INPUT_REQUIRED: 'TASK_STATE_INPUT_REQUIRED',
  AUTH_REQUIRED: 'TASK_STATE_AUTH_REQUIRED',
  COMPLETED: 'TASK_STATE_COMPLETED',
  FAILED: 'TASK_STATE_FAILED',
  CANCELED: 'TASK_STATE_CANCELED',
  REJECTED: 'TASK_STATE_REJECTED'
});

const VALID_TASK_STATES = new Set(Object.values(TASK_STATES));

// State terminal: tidak bisa menerima message baru atau lanjut ke state lain
const TERMINAL_STATES = new Set([
  TASK_STATES.COMPLETED,
  TASK_STATES.FAILED,
  TASK_STATES.CANCELED,
  TASK_STATES.REJECTED
]);

// State interrupted: menunggu input/otorisasi lanjutan pada taskId yang sama
const INTERRUPTED_STATES = new Set([
  TASK_STATES.INPUT_REQUIRED,
  TASK_STATES.AUTH_REQUIRED
]);

// Transisi state yang diperbolehkan oleh state machine Task
const ALLOWED_TRANSITIONS = new Map([
  [TASK_STATES.UNSPECIFIED, new Set([
    TASK_STATES.SUBMITTED,
    TASK_STATES.WORKING,
    TASK_STATES.COMPLETED,
    TASK_STATES.FAILED,
    TASK_STATES.CANCELED,
    TASK_STATES.REJECTED
  ])],
  [TASK_STATES.SUBMITTED, new Set([
    TASK_STATES.WORKING,
    TASK_STATES.INPUT_REQUIRED,
    TASK_STATES.AUTH_REQUIRED,
    TASK_STATES.COMPLETED,
    TASK_STATES.FAILED,
    TASK_STATES.CANCELED,
    TASK_STATES.REJECTED
  ])],
  [TASK_STATES.WORKING, new Set([
    TASK_STATES.WORKING,
    TASK_STATES.INPUT_REQUIRED,
    TASK_STATES.AUTH_REQUIRED,
    TASK_STATES.COMPLETED,
    TASK_STATES.FAILED,
    TASK_STATES.CANCELED,
    TASK_STATES.REJECTED
  ])],
  [TASK_STATES.INPUT_REQUIRED, new Set([
    TASK_STATES.WORKING,
    TASK_STATES.INPUT_REQUIRED,
    TASK_STATES.AUTH_REQUIRED,
    TASK_STATES.COMPLETED,
    TASK_STATES.FAILED,
    TASK_STATES.CANCELED,
    TASK_STATES.REJECTED
  ])],
  [TASK_STATES.AUTH_REQUIRED, new Set([
    TASK_STATES.WORKING,
    TASK_STATES.INPUT_REQUIRED,
    TASK_STATES.AUTH_REQUIRED,
    TASK_STATES.COMPLETED,
    TASK_STATES.FAILED,
    TASK_STATES.CANCELED,
    TASK_STATES.REJECTED
  ])]
]);

// Kode error standar JSON-RPC 2.0 dan error khusus A2A v1.0.1
const ERROR_CODES = Object.freeze({
  PARSE_ERROR: -32700,
  INVALID_REQUEST: -32600,
  METHOD_NOT_FOUND: -32601,
  INVALID_PARAMS: -32602,
  INTERNAL_ERROR: -32603,
  TASK_NOT_FOUND: -32001,
  TASK_NOT_CANCELABLE: -32002,
  PUSH_NOTIFICATION_NOT_SUPPORTED: -32003,
  UNSUPPORTED_OPERATION: -32004,
  CONTENT_TYPE_NOT_SUPPORTED: -32005,
  INVALID_AGENT_RESPONSE: -32006,
  EXTENDED_AGENT_CARD_NOT_CONFIGURED: -32007,
  EXTENSION_SUPPORT_REQUIRED: -32008,
  VERSION_NOT_SUPPORTED: -32009
});

// Pemetaan nama error proto untuk field data['@type']
const A2A_ERROR_NAMES = Object.freeze({
  [ERROR_CODES.TASK_NOT_FOUND]: 'TaskNotFoundError',
  [ERROR_CODES.TASK_NOT_CANCELABLE]: 'TaskNotCancelableError',
  [ERROR_CODES.PUSH_NOTIFICATION_NOT_SUPPORTED]: 'PushNotificationNotSupportedError',
  [ERROR_CODES.UNSUPPORTED_OPERATION]: 'UnsupportedOperationError',
  [ERROR_CODES.CONTENT_TYPE_NOT_SUPPORTED]: 'ContentTypeNotSupportedError',
  [ERROR_CODES.INVALID_AGENT_RESPONSE]: 'InvalidAgentResponseError',
  [ERROR_CODES.EXTENDED_AGENT_CARD_NOT_CONFIGURED]: 'ExtendedAgentCardNotConfiguredError',
  [ERROR_CODES.EXTENSION_SUPPORT_REQUIRED]: 'ExtensionSupportRequiredError',
  [ERROR_CODES.VERSION_NOT_SUPPORTED]: 'VersionNotSupportedError'
});

const PUSH_CONFIG_METHODS = new Set([
  'CreateTaskPushNotificationConfig',
  'GetTaskPushNotificationConfig',
  'ListTaskPushNotificationConfigs',
  'DeleteTaskPushNotificationConfig'
]);

const DEFAULT_HISTORY_LIMIT = 100;

/**
 * Kelas error internal agar handler bisa melempar error A2A / JSON-RPC secara terstruktur.
 */
class A2AError extends Error {
  constructor(code, message, extraData) {
    super(message);
    this.name = A2A_ERROR_NAMES[code] || 'A2AError';
    this.code = code;
    this.extraData = extraData;
  }
}

function isPlainObject(val) {
  return val !== null && typeof val === 'object' && !Array.isArray(val);
}

function cloneJson(val) {
  return val === undefined ? undefined : JSON.parse(JSON.stringify(val));
}

function isTerminalState(state) {
  return TERMINAL_STATES.has(state);
}

function isInterruptedState(state) {
  return INTERRUPTED_STATES.has(state);
}

/**
 * Membentuk objek response error JSON-RPC 2.0 lengkap dengan @type A2A bila kode termasuk -32001..-32009.
 */
function buildJsonRpcError(id, code, message, extraData) {
  const errorName = A2A_ERROR_NAMES[code];
  const errorObj = {
    code,
    message: String(message || errorName || 'Error')
  };

  if (errorName) {
    errorObj.data = Object.assign(
      { '@type': `type.googleapis.com/a2a.v1.${errorName}` },
      isPlainObject(extraData) ? extraData : {}
    );
  } else if (isPlainObject(extraData)) {
    errorObj.data = extraData;
  }

  return {
    jsonrpc: '2.0',
    id: id !== undefined ? id : null,
    error: errorObj
  };
}

function buildJsonRpcResult(id, result) {
  return {
    jsonrpc: '2.0',
    id: id !== undefined ? id : null,
    result
  };
}

/**
 * Menormalkan satu entri AgentSkill agar selalu memiliki field wajib (id, name, description, tags).
 */
function normalizeSkill(skill, fallbackId) {
  const s = isPlainObject(skill) ? skill : {};
  const id = typeof s.id === 'string' && s.id.trim() ? s.id.trim() : fallbackId;
  const name = typeof s.name === 'string' && s.name.trim() ? s.name.trim() : id;
  const description = typeof s.description === 'string' && s.description.trim()
    ? s.description.trim()
    : `Skill ${name}`;
  const rawTags = Array.isArray(s.tags) ? s.tags.filter((t) => typeof t === 'string' && t.trim()) : [];
  const tags = rawTags.length > 0 ? rawTags : [id];

  const out = { id, name, description, tags };
  if (Array.isArray(s.examples) && s.examples.length > 0) out.examples = cloneJson(s.examples);
  if (Array.isArray(s.inputModes) && s.inputModes.length > 0) out.inputModes = cloneJson(s.inputModes);
  if (Array.isArray(s.outputModes) && s.outputModes.length > 0) out.outputModes = cloneJson(s.outputModes);
  if (Array.isArray(s.securityRequirements) && s.securityRequirements.length > 0) {
    out.securityRequirements = cloneJson(s.securityRequirements);
  }
  return out;
}

/**
 * Membangun Agent Card A2A v1.0.1 dari definisi agen dan baseUrl.
 *
 * @param {object} agent - Definisi agen (wajib memiliki id atau slug).
 * @param {string} baseUrl - Base URL publik server (tanpa trailing slash).
 * @returns {object} Agent Card v1.0.1 valid.
 */
function buildAgentCard(agent, baseUrl) {
  if (!isPlainObject(agent)) {
    throw new TypeError('agent harus berupa objek');
  }
  const agentId = String(agent.id || agent.slug || '').trim();
  if (!agentId) {
    throw new TypeError('agent.id wajib diisi');
  }

  const cleanBase = String(baseUrl || '').replace(/\/+$/, '');
  const iface = {
    url: `${cleanBase}/a2a/${encodeURIComponent(agentId)}`,
    protocolBinding: 'JSONRPC',
    protocolVersion: '1.0'
  };
  if (typeof agent.tenant === 'string' && agent.tenant.trim()) {
    iface.tenant = agent.tenant.trim();
  }

  const rawCaps = isPlainObject(agent.capabilities) ? agent.capabilities : {};
  const capabilities = {
    streaming: rawCaps.streaming !== undefined ? Boolean(rawCaps.streaming) : true,
    pushNotifications: rawCaps.pushNotifications !== undefined ? Boolean(rawCaps.pushNotifications) : false,
    extendedAgentCard: rawCaps.extendedAgentCard !== undefined ? Boolean(rawCaps.extendedAgentCard) : false
  };
  if (Array.isArray(rawCaps.extensions) && rawCaps.extensions.length > 0) {
    capabilities.extensions = cloneJson(rawCaps.extensions);
  }

  const defaultInputModes = Array.isArray(agent.defaultInputModes) && agent.defaultInputModes.length > 0
    ? cloneJson(agent.defaultInputModes)
    : ['text/plain'];
  const defaultOutputModes = Array.isArray(agent.defaultOutputModes) && agent.defaultOutputModes.length > 0
    ? cloneJson(agent.defaultOutputModes)
    : ['text/plain'];

  const rawSkills = Array.isArray(agent.skills) && agent.skills.length > 0
    ? agent.skills
    : [{
      id: `${agentId}-general`,
      name: agent.name || agentId,
      description: agent.description || `Layanan agen ${agentId}`,
      tags: ['a2a', agentId]
    }];

  const skills = rawSkills.map((sk, idx) => normalizeSkill(sk, `${agentId}-skill-${idx + 1}`));

  const card = {
    name: String(agent.name || agentId),
    description: String(agent.description || `Agen A2A ${agentId}`),
    supportedInterfaces: [iface],
    version: String(agent.version || '1.0.0'),
    capabilities,
    defaultInputModes,
    defaultOutputModes,
    skills
  };

  if (isPlainObject(agent.provider)) card.provider = cloneJson(agent.provider);
  if (typeof agent.documentationUrl === 'string') card.documentationUrl = agent.documentationUrl;
  if (typeof agent.iconUrl === 'string') card.iconUrl = agent.iconUrl;
  if (isPlainObject(agent.securitySchemes)) card.securitySchemes = cloneJson(agent.securitySchemes);
  if (Array.isArray(agent.securityRequirements)) card.securityRequirements = cloneJson(agent.securityRequirements);
  if (Array.isArray(agent.signatures)) card.signatures = cloneJson(agent.signatures);

  return card;
}

/**
 * Memangkas history Message[] sesuai batas historyLength.
 */
function sliceHistory(history, historyLength) {
  if (!Array.isArray(history)) return [];
  if (historyLength === undefined || historyLength === null) {
    return cloneJson(history);
  }
  if (historyLength <= 0) return [];
  return cloneJson(history.slice(-historyLength));
}

/**
 * Membuat in-memory TaskStore berbasis Map dengan state machine A2A v1.0.1
 * serta mekanisme pub/sub event per task untuk SSE streaming.
 *
 * @param {object} [options]
 * @param {number} [options.historyLength=100] - Batas maksimum jumlah message yang disimpan per task.
 */
function createTaskStore(options) {
  const opts = isPlainObject(options) ? options : {};
  const maxStoredHistory = Number.isInteger(opts.historyLength) && opts.historyLength >= 0
    ? opts.historyLength
    : DEFAULT_HISTORY_LIMIT;

  // Hook opsional: dipanggil dengan task terformat SETIAP kali task dibuat
  // atau diubah (dipakai relay untuk persistensi ke db.js). Kegagalan hook
  // TIDAK BOLEH merusak task live — ditangkap di sini.
  const onTaskChange = typeof opts.onTaskChange === 'function' ? opts.onTaskChange : null;
  function notifyChange(entry) {
    if (!onTaskChange) return;
    try {
      onTaskChange(formatTask(entry));
    } catch (_err) {
      // Abaikan — persistensi gagal tidak boleh merusak task live.
    }
  }

  const tasks = new Map();
  // Listener SSE per taskId untuk mendukung banyak stream sekaligus
  const subscribers = new Map();
  // Urutan pembuatan untuk tie-breaker pengurutan terbaru dulu
  let sequenceCounter = 0;

  function formatTask(entry, formatOpts) {
    const f = isPlainObject(formatOpts) ? formatOpts : {};
    const hLen = f.historyLength !== undefined ? f.historyLength : maxStoredHistory;
    const includeArtifacts = f.includeArtifacts !== undefined ? Boolean(f.includeArtifacts) : true;

    const out = {
      id: entry.task.id,
      contextId: entry.task.contextId,
      status: cloneJson(entry.task.status),
      history: sliceHistory(entry.task.history, hLen)
    };

    if (includeArtifacts) {
      out.artifacts = cloneJson(entry.task.artifacts);
    }
    if (entry.task.metadata !== undefined) {
      out.metadata = cloneJson(entry.task.metadata);
    }
    return out;
  }

  function pushToHistory(task, msg) {
    if (maxStoredHistory === 0) {
      task.history = [];
      return;
    }
    task.history.push(cloneJson(msg));
    if (task.history.length > maxStoredHistory) {
      task.history = task.history.slice(-maxStoredHistory);
    }
  }

  function emitEvent(taskId, streamResponse) {
    const set = subscribers.get(taskId);
    if (!set || set.size === 0) return;
    const payload = cloneJson(streamResponse);
    for (const listener of Array.from(set)) {
      try {
        listener(payload);
      } catch (_err) {
        // Kegagalan satu listener tidak boleh memutus stream lain
      }
    }
  }

  function subscribe(taskId, listener) {
    if (!subscribers.has(taskId)) {
      subscribers.set(taskId, new Set());
    }
    const set = subscribers.get(taskId);
    set.add(listener);
    return () => {
      set.delete(listener);
      if (set.size === 0) {
        subscribers.delete(taskId);
      }
    };
  }

  /**
   * Membuat task baru dengan ID yang di-generate oleh server (crypto.randomUUID).
   */
  function createTask(input) {
    const params = isPlainObject(input) ? input : {};
    const id = crypto.randomUUID();
    const contextId = typeof params.contextId === 'string' && params.contextId.trim()
      ? params.contextId.trim()
      : crypto.randomUUID();
    const now = new Date().toISOString();

    const task = {
      id,
      contextId,
      status: {
        state: TASK_STATES.SUBMITTED,
        timestamp: now
      },
      artifacts: [],
      history: []
    };

    const meta = {};
    if (typeof params.fromAgent === 'string' && params.fromAgent) meta.fromAgent = params.fromAgent;
    if (typeof params.toAgent === 'string' && params.toAgent) meta.toAgent = params.toAgent;
    if (isPlainObject(params.metadata)) Object.assign(meta, params.metadata);
    if (Object.keys(meta).length > 0) {
      task.metadata = cloneJson(meta);
    }

    if (isPlainObject(params.message)) {
      const msg = cloneJson(params.message);
      msg.contextId = contextId;
      msg.taskId = id;
      pushToHistory(task, msg);
    } else if (params.inputText !== undefined && params.inputText !== null) {
      pushToHistory(task, {
        messageId: crypto.randomUUID(),
        role: 'ROLE_USER',
        parts: [{ text: String(params.inputText) }],
        contextId,
        taskId: id
      });
    }

    const entry = { task, seq: ++sequenceCounter };
    tasks.set(id, entry);
    notifyChange(entry);
    return formatTask(entry);
  }

  function getTask(id, getOpts) {
    if (typeof id !== 'string' || !id) return null;
    const entry = tasks.get(id);
    if (!entry) return null;
    return formatTask(entry, getOpts);
  }

  /**
   * Memperbarui task berdasarkan patch: status, appendMessage, appendArtifact, artifacts, metadata.
   * Menegakkan state machine: task terminal tidak boleh diubah lagi atau menerima message baru.
   */
  function updateTask(id, patch) {
    const entry = tasks.get(id);
    if (!entry) {
      throw new A2AError(ERROR_CODES.TASK_NOT_FOUND, `Task tidak ditemukan: ${id}`);
    }
    if (!isPlainObject(patch)) {
      throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'Patch updateTask harus berupa objek');
    }

    const task = entry.task;
    const currentState = task.status.state;

    // Task terminal tidak dapat menerima pesan lanjutan maupun berpindah state
    if (isTerminalState(currentState)) {
      throw new A2AError(
        ERROR_CODES.UNSUPPORTED_OPERATION,
        `Task ${id} sudah dalam state terminal (${currentState}) dan tidak dapat menerima pembaruan`
      );
    }

    if (patch.appendMessage !== undefined) {
      const msg = cloneJson(patch.appendMessage);
      msg.contextId = task.contextId;
      msg.taskId = task.id;
      pushToHistory(task, msg);
    }

    if (patch.appendArtifact !== undefined) {
      const item = patch.appendArtifact;
      const artifact = cloneJson(isPlainObject(item.artifact) ? item.artifact : item);
      if (!artifact.artifactId) {
        artifact.artifactId = crypto.randomUUID();
      }
      const isAppend = Boolean(item.append);
      const existing = isAppend
        ? task.artifacts.find((a) => a.artifactId === artifact.artifactId)
        : null;

      if (existing) {
        if (Array.isArray(artifact.parts)) {
          existing.parts = existing.parts.concat(artifact.parts);
        }
        if (isPlainObject(artifact.metadata)) {
          existing.metadata = Object.assign(existing.metadata || {}, artifact.metadata);
        }
      } else {
        const idx = task.artifacts.findIndex((a) => a.artifactId === artifact.artifactId);
        if (idx >= 0) {
          task.artifacts[idx] = artifact;
        } else {
          task.artifacts.push(artifact);
        }
      }
    }

    if (Array.isArray(patch.artifacts)) {
      task.artifacts = cloneJson(patch.artifacts);
    }

    if (isPlainObject(patch.metadata)) {
      task.metadata = Object.assign(task.metadata || {}, cloneJson(patch.metadata));
    }

    if (patch.status !== undefined) {
      if (!isPlainObject(patch.status) || !VALID_TASK_STATES.has(patch.status.state)) {
        throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'status.state tidak valid');
      }
      const nextState = patch.status.state;
      const allowed = ALLOWED_TRANSITIONS.get(currentState);
      if (!allowed || !allowed.has(nextState)) {
        throw new A2AError(
          ERROR_CODES.UNSUPPORTED_OPERATION,
          `Transisi state tidak valid dari ${currentState} ke ${nextState}`
        );
      }

      const nextStatus = {
        state: nextState,
        timestamp: typeof patch.status.timestamp === 'string' && patch.status.timestamp
          ? patch.status.timestamp
          : new Date().toISOString()
      };
      if (isPlainObject(patch.status.message)) {
        nextStatus.message = cloneJson(patch.status.message);
      }
      task.status = nextStatus;
    }

    const out = formatTask(entry);
    notifyChange(entry);
    return out;
  }

  /**
   * Mendaftar task dengan filter, pengurutan terbaru dulu, dan pagination berbasis pageToken.
   */
  function listTasks(query) {
    const q = isPlainObject(query) ? query : {};
    const includeArtifacts = q.includeArtifacts === true;
    const rawPageSize = q.pageSize !== undefined ? Number(q.pageSize) : 50;
    const pageSize = Number.isFinite(rawPageSize) && rawPageSize >= 1
      ? Math.min(Math.floor(rawPageSize), 100)
      : 50;

    let offset = 0;
    if (typeof q.pageToken === 'string' && q.pageToken !== '') {
      const parsedOffset = Number(q.pageToken);
      if (Number.isInteger(parsedOffset) && parsedOffset >= 0) {
        offset = parsedOffset;
      }
    }

    const afterMs = typeof q.statusTimestampAfter === 'string' && q.statusTimestampAfter
      ? Date.parse(q.statusTimestampAfter)
      : NaN;

    const filtered = [];
    for (const entry of tasks.values()) {
      const t = entry.task;
      if (typeof q.contextId === 'string' && q.contextId && t.contextId !== q.contextId) continue;
      if (typeof q.status === 'string' && q.status && t.status.state !== q.status) continue;
      if (!Number.isNaN(afterMs)) {
        const ts = Date.parse(t.status.timestamp);
        if (Number.isNaN(ts) || ts < afterMs) continue;
      }
      filtered.push(entry);
    }

    // Urutkan berdasarkan status.timestamp terbaru dulu, lalu sequenceCounter menurun
    filtered.sort((a, b) => {
      const ta = Date.parse(a.task.status.timestamp) || 0;
      const tb = Date.parse(b.task.status.timestamp) || 0;
      if (tb !== ta) return tb - ta;
      return b.seq - a.seq;
    });

    const totalSize = filtered.length;
    const slice = filtered.slice(offset, offset + pageSize);
    const nextOffset = offset + slice.length;
    const nextPageToken = nextOffset < totalSize ? String(nextOffset) : '';

    return {
      tasks: slice.map((entry) => formatTask(entry, {
        historyLength: q.historyLength,
        includeArtifacts
      })),
      nextPageToken,
      pageSize,
      totalSize
    };
  }

  return {
    createTask,
    getTask,
    updateTask,
    listTasks,
    subscribe,
    emitEvent
  };
}

/**
 * Validasi satu Part A2A v1.0 (oneof text|raw|url|data, tanpa discriminator kind).
 */
function validatePart(part, index) {
  if (!isPlainObject(part)) {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, `parts[${index}] harus berupa objek`);
  }
  if ('kind' in part) {
    throw new A2AError(
      ERROR_CODES.INVALID_PARAMS,
      `parts[${index}] tidak boleh memakai field usang 'kind' pada A2A v1.0`
    );
  }

  const contentKeys = ['text', 'raw', 'url', 'data'].filter((k) => part[k] !== undefined);
  if (contentKeys.length !== 1) {
    throw new A2AError(
      ERROR_CODES.INVALID_PARAMS,
      `parts[${index}] wajib memiliki tepat satu field konten (text, raw, url, atau data)`
    );
  }

  const key = contentKeys[0];
  if (key === 'text' && typeof part.text !== 'string') {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, `parts[${index}].text harus berupa string`);
  }
  if (key === 'raw' && typeof part.raw !== 'string') {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, `parts[${index}].raw harus berupa string base64`);
  }
  if (key === 'url' && (typeof part.url !== 'string' || !part.url.trim())) {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, `parts[${index}].url harus berupa string URL non-kosong`);
  }
  if (key === 'data' && part.data === null) {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, `parts[${index}].data tidak boleh null`);
  }
}

/**
 * Validasi Message masuk pada SendMessage / SendStreamingMessage.
 */
function validateIncomingMessage(message) {
  if (!isPlainObject(message)) {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params.message wajib berupa objek');
  }
  if (typeof message.messageId !== 'string' || !message.messageId.trim()) {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'message.messageId wajib diisi');
  }
  if (message.role !== 'ROLE_USER') {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'message.role harus ROLE_USER');
  }
  if (!Array.isArray(message.parts) || message.parts.length < 1) {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'message.parts minimal berisi 1 elemen');
  }
  for (let i = 0; i < message.parts.length; i += 1) {
    validatePart(message.parts[i], i);
  }
  if (message.contextId !== undefined && (typeof message.contextId !== 'string' || !message.contextId.trim())) {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'message.contextId harus berupa string non-kosong');
  }
  if (message.taskId !== undefined && (typeof message.taskId !== 'string' || !message.taskId.trim())) {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'message.taskId harus berupa string non-kosong');
  }
}

/**
 * Validasi SendMessageConfiguration serta kecocokan output mode bila ada.
 */
function validateConfiguration(config, agentCard) {
  if (config === undefined) return {};
  if (!isPlainObject(config)) {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params.configuration harus berupa objek');
  }
  if (config.returnImmediately !== undefined && typeof config.returnImmediately !== 'boolean') {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'configuration.returnImmediately harus boolean');
  }
  if (config.historyLength !== undefined) {
    if (!Number.isInteger(config.historyLength) || config.historyLength < 0) {
      throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'configuration.historyLength harus integer >= 0');
    }
  }
  if (config.acceptedOutputModes !== undefined) {
    if (!Array.isArray(config.acceptedOutputModes) || config.acceptedOutputModes.some((m) => typeof m !== 'string')) {
      throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'configuration.acceptedOutputModes harus array string');
    }
    if (config.acceptedOutputModes.length > 0 && agentCard && Array.isArray(agentCard.defaultOutputModes)) {
      const supported = new Set(agentCard.defaultOutputModes);
      const hasMatch = config.acceptedOutputModes.some((m) => supported.has(m));
      if (!hasMatch) {
        throw new A2AError(
          ERROR_CODES.CONTENT_TYPE_NOT_SUPPORTED,
          'Output mode yang diminta tidak didukung agen'
        );
      }
    }
  }
  return config;
}

/**
 * Mengekstrak teks ringkas dari parts sebuah Message.
 */
function extractTextFromMessage(message) {
  if (!message || !Array.isArray(message.parts)) return '';
  const chunks = [];
  for (const part of message.parts) {
    if (typeof part.text === 'string') {
      chunks.push(part.text);
    } else if (typeof part.url === 'string') {
      chunks.push(part.url);
    } else if (part.data !== undefined) {
      chunks.push(JSON.stringify(part.data));
    } else if (typeof part.raw === 'string') {
      chunks.push(`[raw:${part.raw.length}]`);
    }
  }
  return chunks.join('\n');
}

/**
 * Executor bawaan tanpa AI/model: meng-echo input user sebagai Artifact.
 */
async function mockExecutor({ message, task, onEvent }) {
  const inputText = extractTextFromMessage(message);
  await Promise.resolve();
  await onEvent({
    artifactUpdate: {
      taskId: task.id,
      contextId: task.contextId,
      artifact: {
        artifactId: crypto.randomUUID(),
        name: 'Echo Output',
        parts: [{ text: `Echo: ${inputText}` }]
      },
      append: false,
      lastChunk: true
    }
  });
}

/**
 * Menormalkan event dari executor (mendukung format StreamResponse canonical maupun shorthand).
 */
function normalizeExecutorEvent(rawEvent, task) {
  if (!isPlainObject(rawEvent)) {
    throw new A2AError(ERROR_CODES.INVALID_AGENT_RESPONSE, 'Event dari executor harus berupa objek');
  }

  if (isPlainObject(rawEvent.statusUpdate)) {
    const su = rawEvent.statusUpdate;
    const state = su.status && su.status.state;
    if (!VALID_TASK_STATES.has(state)) {
      throw new A2AError(ERROR_CODES.INVALID_AGENT_RESPONSE, 'statusUpdate.status.state tidak valid');
    }
    return {
      statusUpdate: {
        taskId: su.taskId || task.id,
        contextId: su.contextId || task.contextId,
        status: {
          state,
          timestamp: (su.status && su.status.timestamp) || new Date().toISOString(),
          ...(isPlainObject(su.status && su.status.message) ? { message: su.status.message } : {})
        },
        ...(isPlainObject(su.metadata) ? { metadata: su.metadata } : {})
      }
    };
  }

  if (isPlainObject(rawEvent.artifactUpdate)) {
    const au = rawEvent.artifactUpdate;
    if (!isPlainObject(au.artifact) || !Array.isArray(au.artifact.parts) || au.artifact.parts.length < 1) {
      throw new A2AError(ERROR_CODES.INVALID_AGENT_RESPONSE, 'artifactUpdate.artifact.parts minimal 1 part');
    }
    const artifact = cloneJson(au.artifact);
    if (!artifact.artifactId) artifact.artifactId = crypto.randomUUID();
    return {
      artifactUpdate: {
        taskId: au.taskId || task.id,
        contextId: au.contextId || task.contextId,
        artifact,
        ...(au.append !== undefined ? { append: Boolean(au.append) } : {}),
        ...(au.lastChunk !== undefined ? { lastChunk: Boolean(au.lastChunk) } : {}),
        ...(isPlainObject(au.metadata) ? { metadata: au.metadata } : {})
      }
    };
  }

  throw new A2AError(
    ERROR_CODES.INVALID_AGENT_RESPONSE,
    'Event dari executor harus berisi statusUpdate atau artifactUpdate'
  );
}

/**
 * Menyiapkan atau melanjutkan Task dari SendMessage / SendStreamingMessage,
 * lalu transisi ke TASK_STATE_WORKING sebelum memanggil executor.
 */
function prepareTaskForMessage(taskStore, message, agent) {
  const cleanMsg = cloneJson(message);

  if (cleanMsg.taskId) {
    const existing = taskStore.getTask(cleanMsg.taskId);
    if (!existing) {
      throw new A2AError(ERROR_CODES.TASK_NOT_FOUND, `Task tidak ditemukan: ${cleanMsg.taskId}`);
    }
    if (isTerminalState(existing.status.state)) {
      throw new A2AError(
        ERROR_CODES.UNSUPPORTED_OPERATION,
        `Task ${cleanMsg.taskId} sudah terminal (${existing.status.state}) dan tidak bisa menerima message lagi`
      );
    }
    if (cleanMsg.contextId && cleanMsg.contextId !== existing.contextId) {
      throw new A2AError(
        ERROR_CODES.INVALID_PARAMS,
        'contextId pada message tidak cocok dengan contextId task'
      );
    }
    cleanMsg.contextId = existing.contextId;
    return taskStore.updateTask(existing.id, {
      appendMessage: cleanMsg,
      status: { state: TASK_STATES.WORKING }
    });
  }

  const created = taskStore.createTask({
    contextId: cleanMsg.contextId,
    toAgent: agent && (agent.id || agent.slug),
    message: cleanMsg
  });

  return taskStore.updateTask(created.id, {
    status: { state: TASK_STATES.WORKING }
  });
}

/**
 * Menjalankan executor untuk sebuah task dan mempublikasikan event ke taskStore.
 */
function executeTaskAsync({ taskStore, executor, agent, message, task }) {
  const fn = typeof executor === 'function' ? executor : mockExecutor;

  const onEvent = async (rawEvent) => {
    const latest = taskStore.getTask(task.id);
    if (!latest || isTerminalState(latest.status.state)) return;

    const normalized = normalizeExecutorEvent(rawEvent, latest);

    if (normalized.artifactUpdate) {
      taskStore.updateTask(task.id, { appendArtifact: normalized.artifactUpdate });
      taskStore.emitEvent(task.id, normalized);
      return;
    }

    if (normalized.statusUpdate) {
      const updated = taskStore.updateTask(task.id, { status: normalized.statusUpdate.status });
      normalized.statusUpdate.status = updated.status;
      taskStore.emitEvent(task.id, normalized);
    }
  };

  return (async () => {
    try {
      await fn({
        agent: agent || {},
        message: cloneJson(message),
        task: cloneJson(task),
        onEvent
      });

      const current = taskStore.getTask(task.id);
      if (current && !isTerminalState(current.status.state) && !isInterruptedState(current.status.state)) {
        const completed = taskStore.updateTask(task.id, {
          status: { state: TASK_STATES.COMPLETED }
        });
        taskStore.emitEvent(task.id, {
          statusUpdate: {
            taskId: completed.id,
            contextId: completed.contextId,
            status: completed.status
          }
        });
      }
    } catch (err) {
      const current = taskStore.getTask(task.id);
      if (current && !isTerminalState(current.status.state)) {
        const failStatus = {
          state: TASK_STATES.FAILED,
          message: {
            messageId: crypto.randomUUID(),
            role: 'ROLE_AGENT',
            parts: [{ text: err && err.message ? err.message : 'Eksekusi gagal' }],
            contextId: current.contextId,
            taskId: current.id
          }
        };
        const failed = taskStore.updateTask(task.id, { status: failStatus });
        taskStore.emitEvent(task.id, {
          statusUpdate: {
            taskId: failed.id,
            contextId: failed.contextId,
            status: failed.status
          }
        });
      }
    }
  })();
}

/**
 * Menulis satu frame SSE berisi envelope JSON-RPC 2.0 lengkap.
 */
function writeSseFrame(res, reqId, streamResponse) {
  const envelope = buildJsonRpcResult(reqId, streamResponse);
  res.write(`data: ${JSON.stringify(envelope)}\n\n`);
}

/**
 * Membuka stream SSE untuk task, mengirim snapshot awal, dan menutup stream saat task terminal.
 */
function openTaskSseStream({ res, reqId, taskStore, initialTask, onReady }) {
  res.writeHead(200, {
    'Content-Type': 'text/event-stream; charset=utf-8',
    'Cache-Control': 'no-cache, no-transform',
    Connection: 'keep-alive'
  });

  let closed = false;
  let unsubscribe = () => {};

  const closeStream = () => {
    if (closed) return;
    closed = true;
    unsubscribe();
    if (!res.writableEnded) {
      res.end();
    }
  };

  res.on('close', closeStream);

  // Daftarkan subscriber sebelum mengirim snapshot agar tidak ada event terlewat
  unsubscribe = taskStore.subscribe(initialTask.id, (event) => {
    if (closed) return;
    writeSseFrame(res, reqId, event);
    if (event.statusUpdate && event.statusUpdate.status && isTerminalState(event.statusUpdate.status.state)) {
      closeStream();
    }
  });

  // Event pertama WAJIB snapshot Task saat ini
  writeSseFrame(res, reqId, { task: initialTask });

  if (isTerminalState(initialTask.status.state)) {
    closeStream();
    return;
  }

  if (typeof onReady === 'function') {
    onReady();
  }
}

/**
 * Menunggu task hingga mencapai state terminal atau interrupted (untuk blocking SendMessage).
 */
function waitForTaskSettle(taskStore, taskId, execPromise) {
  const current = taskStore.getTask(taskId);
  if (current && (isTerminalState(current.status.state) || isInterruptedState(current.status.state))) {
    return Promise.resolve(current);
  }

  return new Promise((resolve) => {
    let settled = false;
    let unsubscribe = () => {};

    const finish = () => {
      if (settled) return;
      settled = true;
      unsubscribe();
      resolve(taskStore.getTask(taskId));
    };

    unsubscribe = taskStore.subscribe(taskId, (event) => {
      if (event.statusUpdate && event.statusUpdate.status) {
        const st = event.statusUpdate.status.state;
        if (isTerminalState(st) || isInterruptedState(st)) {
          finish();
        }
      }
    });

    if (execPromise && typeof execPromise.then === 'function') {
      execPromise.then(() => {
        const latest = taskStore.getTask(taskId);
        if (!latest || isTerminalState(latest.status.state) || isInterruptedState(latest.status.state)) {
          finish();
        }
      });
    }
  });
}

function validateHistoryLengthParam(val) {
  if (val === undefined) return undefined;
  if (!Number.isInteger(val) || val < 0) {
    throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'historyLength harus integer >= 0');
  }
  return val;
}

/**
 * Dispatcher JSON-RPC 2.0 untuk seluruh operasi A2A v1.0.1.
 *
 * @param {string|Buffer|object} reqBody - Body JSON-RPC mentah atau objek yang sudah di-parse.
 * @param {object} ctx - Konteks eksekusi ({ a2aVersion, agent, agentCard, taskStore, executor, res }).
 */
async function handleJsonRpc(reqBody, ctx) {
  const context = isPlainObject(ctx) ? ctx : {};
  let parsed;

  if (typeof reqBody === 'string' || Buffer.isBuffer(reqBody)) {
    const rawText = Buffer.isBuffer(reqBody) ? reqBody.toString('utf8') : reqBody;
    try {
      parsed = JSON.parse(rawText);
    } catch (_err) {
      return buildJsonRpcError(null, ERROR_CODES.PARSE_ERROR, 'Parse error: body bukan JSON valid');
    }
  } else {
    parsed = reqBody;
  }

  if (!isPlainObject(parsed) || parsed.jsonrpc !== '2.0' || typeof parsed.method !== 'string' || !parsed.method) {
    const errId = isPlainObject(parsed) && parsed.id !== undefined ? parsed.id : null;
    return buildJsonRpcError(errId, ERROR_CODES.INVALID_REQUEST, 'Invalid Request: format JSON-RPC 2.0 tidak valid');
  }

  const reqId = parsed.id !== undefined ? parsed.id : null;
  const method = parsed.method;
  const params = parsed.params;

  // Validasi header wajib A2A-Version: 1.0
  const a2aVersion = typeof context.a2aVersion === 'string' ? context.a2aVersion.trim() : '';
  if (a2aVersion !== '1.0') {
    return buildJsonRpcError(
      reqId,
      ERROR_CODES.VERSION_NOT_SUPPORTED,
      `Versi A2A tidak didukung: '${a2aVersion || 'kosong'}'. Wajib '1.0'.`
    );
  }

  const taskStore = context.taskStore || createTaskStore();
  const agent = context.agent || { id: 'default', name: 'Default Agent' };
  const agentCard = context.agentCard || null;
  const executor = context.executor || mockExecutor;

  try {
    if (PUSH_CONFIG_METHODS.has(method)) {
      throw new A2AError(
        ERROR_CODES.PUSH_NOTIFICATION_NOT_SUPPORTED,
        `Operasi ${method} tidak didukung karena pushNotifications bernilai false`
      );
    }

    if (method === 'GetExtendedAgentCard') {
      throw new A2AError(
        ERROR_CODES.EXTENDED_AGENT_CARD_NOT_CONFIGURED,
        'Extended Agent Card tidak dikonfigurasi pada agen ini'
      );
    }

    if (method === 'SendMessage' || method === 'SendStreamingMessage') {
      if (!isPlainObject(params)) {
        throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params wajib berupa objek');
      }
      if (method === 'SendStreamingMessage' && agentCard && agentCard.capabilities && !agentCard.capabilities.streaming) {
        throw new A2AError(ERROR_CODES.UNSUPPORTED_OPERATION, 'Agen tidak mendukung streaming');
      }

      validateIncomingMessage(params.message);
      const config = validateConfiguration(params.configuration, agentCard);
      const task = prepareTaskForMessage(taskStore, params.message, agent);

      if (method === 'SendStreamingMessage') {
        if (context.res) {
          openTaskSseStream({
            res: context.res,
            reqId,
            taskStore,
            initialTask: task,
            onReady: () => {
              executeTaskAsync({ taskStore, executor, agent, message: params.message, task });
            }
          });
          return null;
        }

        // Mode tanpa HTTP res (mis. pemanggilan langsung): kumpulkan event SSE
        const events = [{ task }];
        const unsub = taskStore.subscribe(task.id, (ev) => events.push(ev));
        await executeTaskAsync({ taskStore, executor, agent, message: params.message, task });
        unsub();
        return events.map((ev) => buildJsonRpcResult(reqId, ev));
      }

      const execPromise = executeTaskAsync({ taskStore, executor, agent, message: params.message, task });

      if (config.returnImmediately === true) {
        const immediateTask = taskStore.getTask(task.id, { historyLength: config.historyLength });
        return buildJsonRpcResult(reqId, { task: immediateTask });
      }

      await waitForTaskSettle(taskStore, task.id, execPromise);
      const finalTask = taskStore.getTask(task.id, { historyLength: config.historyLength });
      return buildJsonRpcResult(reqId, { task: finalTask });
    }

    if (method === 'GetTask') {
      if (!isPlainObject(params) || typeof params.id !== 'string' || !params.id.trim()) {
        throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params.id wajib diisi');
      }
      const historyLength = validateHistoryLengthParam(params.historyLength);
      const task = taskStore.getTask(params.id.trim(), { historyLength });
      if (!task) {
        throw new A2AError(ERROR_CODES.TASK_NOT_FOUND, `Task tidak ditemukan: ${params.id}`);
      }
      return buildJsonRpcResult(reqId, task);
    }

    if (method === 'ListTasks') {
      if (params !== undefined && !isPlainObject(params)) {
        throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params harus berupa objek');
      }
      const p = params || {};
      if (p.contextId !== undefined && typeof p.contextId !== 'string') {
        throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params.contextId harus berupa string');
      }
      if (p.status !== undefined && !VALID_TASK_STATES.has(p.status)) {
        throw new A2AError(ERROR_CODES.INVALID_PARAMS, `params.status tidak valid: ${p.status}`);
      }
      if (p.pageSize !== undefined && (!Number.isInteger(p.pageSize) || p.pageSize < 1 || p.pageSize > 100)) {
        throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params.pageSize harus integer 1..100');
      }
      if (p.pageToken !== undefined && typeof p.pageToken !== 'string') {
        throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params.pageToken harus berupa string');
      }
      if (p.includeArtifacts !== undefined && typeof p.includeArtifacts !== 'boolean') {
        throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params.includeArtifacts harus boolean');
      }
      if (p.statusTimestampAfter !== undefined) {
        if (typeof p.statusTimestampAfter !== 'string' || Number.isNaN(Date.parse(p.statusTimestampAfter))) {
          throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params.statusTimestampAfter harus timestamp ISO 8601 valid');
        }
      }
      const historyLength = validateHistoryLengthParam(p.historyLength);
      const result = taskStore.listTasks({
        contextId: p.contextId,
        status: p.status,
        pageSize: p.pageSize,
        pageToken: p.pageToken,
        historyLength,
        statusTimestampAfter: p.statusTimestampAfter,
        includeArtifacts: p.includeArtifacts
      });
      return buildJsonRpcResult(reqId, result);
    }

    if (method === 'CancelTask') {
      if (!isPlainObject(params) || typeof params.id !== 'string' || !params.id.trim()) {
        throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params.id wajib diisi');
      }
      const task = taskStore.getTask(params.id.trim());
      if (!task) {
        throw new A2AError(ERROR_CODES.TASK_NOT_FOUND, `Task tidak ditemukan: ${params.id}`);
      }
      if (task.status.state === TASK_STATES.CANCELED) {
        return buildJsonRpcResult(reqId, task);
      }
      if (isTerminalState(task.status.state)) {
        throw new A2AError(
          ERROR_CODES.TASK_NOT_CANCELABLE,
          `Task ${task.id} dalam state ${task.status.state} dan tidak dapat dibatalkan`
        );
      }

      const canceled = taskStore.updateTask(task.id, {
        status: { state: TASK_STATES.CANCELED }
      });
      taskStore.emitEvent(canceled.id, {
        statusUpdate: {
          taskId: canceled.id,
          contextId: canceled.contextId,
          status: canceled.status
        }
      });
      return buildJsonRpcResult(reqId, canceled);
    }

    if (method === 'SubscribeToTask') {
      if (!isPlainObject(params) || typeof params.id !== 'string' || !params.id.trim()) {
        throw new A2AError(ERROR_CODES.INVALID_PARAMS, 'params.id wajib diisi');
      }
      if (agentCard && agentCard.capabilities && !agentCard.capabilities.streaming) {
        throw new A2AError(ERROR_CODES.UNSUPPORTED_OPERATION, 'Agen tidak mendukung streaming');
      }
      const task = taskStore.getTask(params.id.trim());
      if (!task) {
        throw new A2AError(ERROR_CODES.TASK_NOT_FOUND, `Task tidak ditemukan: ${params.id}`);
      }
      if (isTerminalState(task.status.state)) {
        throw new A2AError(
          ERROR_CODES.UNSUPPORTED_OPERATION,
          `Task ${task.id} sudah terminal (${task.status.state}) sehingga tidak bisa di-subscribe`
        );
      }

      if (context.res) {
        openTaskSseStream({
          res: context.res,
          reqId,
          taskStore,
          initialTask: task
        });
        return null;
      }
      return [buildJsonRpcResult(reqId, { task })];
    }

    return buildJsonRpcError(reqId, ERROR_CODES.METHOD_NOT_FOUND, `Method tidak dikenal: ${method}`);
  } catch (err) {
    if (err instanceof A2AError) {
      return buildJsonRpcError(reqId, err.code, err.message, err.extraData);
    }
    return buildJsonRpcError(reqId, ERROR_CODES.INTERNAL_ERROR, err && err.message ? err.message : 'Internal error');
  }
}

/**
 * Mengubah daftar agents (Array, Map, atau Object) menjadi Map<slug, agent>.
 */
function normalizeAgentsMap(agents) {
  const map = new Map();
  if (Array.isArray(agents)) {
    for (const item of agents) {
      if (!isPlainObject(item)) continue;
      const id = String(item.id || item.slug || '').trim();
      if (id) map.set(id, Object.assign({ id }, item));
    }
  } else if (agents instanceof Map) {
    for (const [k, v] of agents.entries()) {
      const id = String((v && (v.id || v.slug)) || k).trim();
      if (id && isPlainObject(v)) map.set(id, Object.assign({ id }, v));
    }
  } else if (isPlainObject(agents)) {
    for (const [k, v] of Object.entries(agents)) {
      if (!isPlainObject(v)) continue;
      const id = String(v.id || v.slug || k).trim();
      if (id) map.set(id, Object.assign({ id }, v));
    }
  }
  return map;
}

function sendJson(res, statusCode, payload) {
  res.writeHead(statusCode, { 'Content-Type': 'application/json; charset=utf-8' });
  res.end(JSON.stringify(payload));
  // Kontrak handler: true = request sudah dijawab. (Di prototipe, sendJson
  // mengembalikan undefined sehingga handler selalu "tidak ditangani" —
  // itu membuat wrapper di server.js menulis 404 kedua dan relay CRASH
  // dengan ERR_HTTP_HEADERS_SENT; diperbaiki di sini.)
  return true;
}

// Kanonikalisasi JSON (kunci terurut) untuk ETag deterministik.
function canonicalize(value) {
  if (Array.isArray(value)) {
    return value.map((item) => (item === undefined || typeof item === 'function' || typeof item === 'symbol' ? null : canonicalize(item)));
  }
  if (isPlainObject(value)) {
    const out = {};
    for (const key of Object.keys(value).sort()) {
      const prop = value[key];
      if (prop !== undefined && typeof prop !== 'function' && typeof prop !== 'symbol') {
        out[key] = canonicalize(prop);
      }
    }
    return out;
  }
  return value;
}

// ETag SHA-256 deterministik untuk Agent Card (desain §4).
function cardEtag(card) {
  const json = JSON.stringify(canonicalize(card));
  const digest = crypto.createHash('sha256').update(json, 'utf8').digest('hex');
  return `"${digest}"`;
}

// Kirim card JSON dengan ETag + Cache-Control (desain §4: SHOULD).
// Klien yang mengirim If-None-Match yang cocok mendapat 304.
function sendCardJson(req, res, card) {
  const etag = cardEtag(card);
  const headers = {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'public, max-age=300',
    ETag: etag,
  };
  if (req.headers && req.headers['if-none-match'] === etag) {
    res.writeHead(304, headers);
    res.end();
    return true;
  }
  res.writeHead(200, headers);
  res.end(JSON.stringify(card));
  return true;
}

function readRequestBody(req, maxBytes) {
  const limit = maxBytes || 5 * 1024 * 1024;
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', (chunk) => {
      total += chunk.length;
      if (total > limit) {
        reject(new Error('Request body terlalu besar'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

/**
 * Membuat HTTP request handler (req, res) untuk Node http server.
 *
 * Route yang disediakan:
 * - GET /.well-known/agent-card.json (card hub)
 * - GET /a2a/agents (daftar ringkas agen)
 * - GET /a2a/:slug/agent-card.json (card agen)
 * - POST /a2a/:slug (JSON-RPC 2.0 + SSE)
 * - GET /health
 */
function createHttpHandler(options) {
  const opts = isPlainObject(options) ? options : {};
  const agentsMap = normalizeAgentsMap(opts.agents);
  const store = opts.taskStore || createTaskStore();
  const executor = typeof opts.executor === 'function' ? opts.executor : mockExecutor;

  function resolveBaseUrl(req) {
    if (typeof opts.baseUrl === 'function') return String(opts.baseUrl(req) || '').replace(/\/+$/, '');
    if (typeof opts.baseUrl === 'string' && opts.baseUrl.trim()) return opts.baseUrl.trim().replace(/\/+$/, '');
    const host = (req && req.headers && req.headers.host) || '127.0.0.1';
    return `http://${host}`;
  }

  function buildHubCard(baseUrl) {
    // Card hub Suki Relay (desain §4): name "Suki Relay", interface {base}/a2a,
    // skills chat_all + handoff + discovery, deskripsi berisi roster agen.
    // (Menggantikan hub generik prototipe yang bernama "A2A Hub".)
    const list = Array.from(agentsMap.values());
    const roster = list.length > 0
      ? list.map((a) => `${a.name || a.id} (${a.id}, grup: ${a.group || 'umum'})`).join('; ')
      : 'belum ada agen terdaftar';
    const agentIds = list.map((a) => a.id);
    const hubVersion = typeof opts.hubVersion === 'string' && opts.hubVersion ? opts.hubVersion : '1.0.0';
    return {
      name: 'Suki Relay',
      description: `Hub A2A Suki Relay untuk routing, handoff, dan discovery (${list.length} agen: ${roster}).`,
      supportedInterfaces: [
        {
          url: `${String(baseUrl).replace(/\/+$/, '')}/a2a`,
          protocolBinding: 'JSONRPC',
          protocolVersion: '1.0',
        },
      ],
      version: hubVersion,
      capabilities: { streaming: true, pushNotifications: false, extendedAgentCard: false },
      defaultInputModes: ['text/plain'],
      defaultOutputModes: ['text/plain'],
      skills: [
        {
          id: 'chat_all',
          name: 'Chat Semua Agen',
          description: `Mengirim pesan atau broadcast percakapan ke agen yang terhubung di Suki Relay (${list.length} agen).`,
          tags: ['chat', 'broadcast', 'multi-agent', ...agentIds],
        },
        {
          id: 'handoff',
          name: 'Serah Terima Antar Agen',
          description: 'Mengarahkan dan mendelegasikan tugas antar-agen secara terstruktur di Suki Relay.',
          tags: ['handoff', 'routing', 'delegation'],
        },
        {
          id: 'discovery',
          name: 'Discovery Agen',
          description: `Menemukan kapabilitas dan daftar agen aktif di Suki Relay: ${roster}.`,
          tags: ['discovery', 'catalog', 'agents', ...agentIds],
        },
      ],
    };
  }

  return async function a2aHttpHandler(req, res) {
    try {
      const urlObj = new URL(req.url || '/', 'http://localhost');
      const pathname = urlObj.pathname;
      const method = (req.method || 'GET').toUpperCase();
      const baseUrl = resolveBaseUrl(req);

      if (method === 'GET' && pathname === '/health') {
        return sendJson(res, 200, {
          status: 'ok',
          protocol: 'A2A',
          version: '1.0',
          agents: agentsMap.size
        });
      }

      if (method === 'GET' && pathname === '/.well-known/agent-card.json') {
        return sendCardJson(req, res, buildHubCard(baseUrl));
      }

      if (method === 'GET' && pathname === '/a2a/agents') {
        const list = [];
        for (const ag of agentsMap.values()) {
          list.push({
            id: ag.id,
            name: ag.name || ag.id,
            description: ag.description || '',
            version: ag.version || '1.0.0',
            cardUrl: `${baseUrl}/a2a/${encodeURIComponent(ag.id)}/agent-card.json`,
            rpcUrl: `${baseUrl}/a2a/${encodeURIComponent(ag.id)}`
          });
        }
        return sendJson(res, 200, { agents: list });
      }

      const cardMatch = pathname.match(/^\/a2a\/([^/]+)\/agent-card\.json$/);
      if (method === 'GET' && cardMatch) {
        const slug = decodeURIComponent(cardMatch[1]);
        const agent = agentsMap.get(slug);
        if (!agent) {
          return sendJson(res, 404, { error: 'Agent tidak ditemukan', slug });
        }
        return sendCardJson(req, res, buildAgentCard(agent, baseUrl));
      }

      const rpcMatch = pathname.match(/^\/a2a\/([^/]+)$/);
      if (method === 'POST' && rpcMatch) {
        const slug = decodeURIComponent(rpcMatch[1]);
        const agent = agentsMap.get(slug);
        if (!agent) {
          return sendJson(res, 404, buildJsonRpcError(
            null,
            ERROR_CODES.METHOD_NOT_FOUND,
            `Agen tidak dikenal: ${slug}`
          ));
        }

        let rawBody;
        try {
          // Batas body 1 MB (desain §3).
          rawBody = await readRequestBody(req, 1024 * 1024);
        } catch (_err) {
          // Body terlalu besar / stream rusak — jawab 413 bila socket masih hidup.
          if (!res.headersSent) {
            try {
              return sendJson(res, 413, { error: 'Body JSON-RPC terlalu besar (maks 1 MB)' });
            } catch (_e) { /* socket sudah putus */ }
          }
          return true;
        }
        const rawVersionHeader = req.headers['a2a-version'];
        const a2aVersion = Array.isArray(rawVersionHeader) ? rawVersionHeader[0] : rawVersionHeader;
        const agentCard = buildAgentCard(agent, baseUrl);

        const rpcResponse = await handleJsonRpc(rawBody, {
          a2aVersion,
          agent,
          agentCard,
          taskStore: store,
          executor,
          res,
          req
        });

        // Jika response sudah dikirim lewat SSE stream, tidak perlu kirim JSON lagi
        if (rpcResponse === null || res.headersSent) {
          return true;
        }
        return sendJson(res, 200, rpcResponse);
      }

      return sendJson(res, 404, { error: 'Endpoint tidak ditemukan' });
    } catch (err) {
      if (!res.headersSent) {
        sendJson(res, 500, buildJsonRpcError(
          null,
          ERROR_CODES.INTERNAL_ERROR,
          err && err.message ? err.message : 'Internal server error'
        ));
      } else if (!res.writableEnded) {
        res.end();
      }
      return true;
    }
  };
}

// ---------------------------------------------------------------- wiring Suki
// Bagian ini KHUSUS Suki Relay (bukan bagian prototipe standalone):
// kartu agen dari agents.json/rules.json, executor askBrain, persistensi
// task ke db.js, dan factory handler HTTP A2A untuk server.js.

// Skill ketiga per grup (desain §4). ID mengikuti domain grup.
const GROUP_SKILLS = Object.freeze({
  Pimpinan: { id: 'keputusan', name: 'Keputusan', tags: ['keputusan', 'pimpinan'] },
  Desain: { id: 'desain', name: 'Desain', tags: ['desain', 'visual'] },
  Operasional: { id: 'koordinasi', name: 'Koordinasi', tags: ['koordinasi', 'operasional'] },
  Konten: { id: 'konten', name: 'Konten', tags: ['konten', 'produksi'] },
});

function firstSentence(text, maxLen) {
  const clean = String(text || '').replace(/\s+/g, ' ').trim();
  if (!clean) return '';
  const m = clean.match(/^(.{10,}?[.!?])(\s|$)/);
  const sentence = m ? m[1].trim() : clean;
  const limit = maxLen || 200;
  return sentence.length > limit ? `${sentence.slice(0, limit - 1).trim()}…` : sentence;
}

// Kalimat jobdesk dari rules agen: cari penanda "JOBDESK:" lalu ambil
// kalimat pertamanya. CATATAN (penyimpangan sadar dari desain §4):
// desain meminta "satu kalimat pertama rules.json", tetapi kalimat pertama
// rules SELALU paket ATURAN DASAR yang identik untuk semua agen — sebagai
// deskripsi skill itu tidak membedakan agen. Yang dipakai di sini adalah
// kalimat JOBDESK (jobdesk spesifik agen itu); bila tidak ada, pakai role.
function jobdeskSentence(rulesText) {
  const text = String(rulesText || '');
  const idx = text.search(/JOBDESK\s*:/i);
  if (idx === -1) return '';
  return firstSentence(text.slice(idx + 8), 200);
}

// Membangun Agent Card A2A v1.0.1 untuk satu agen Suki (desain §4):
// skills chat + handoff + skill grup; description = role — persona.
function buildSukiAgentCard(agent, rulesText, baseUrl, version) {
  const group = String(agent.group || '').trim();
  const gs = GROUP_SKILLS[group] || { id: 'tugas', name: 'Tugas', tags: ['tugas'] };
  const groupTag = group ? group.toLowerCase() : 'umum';
  const jobdesk = jobdeskSentence(rulesText);
  const skills = [
    {
      id: 'chat',
      name: 'Chat',
      description: `Menjawab chat sebagai ${agent.name} (${group || 'Suki Office'}).`,
      tags: ['chat', groupTag],
    },
    {
      id: 'handoff',
      name: 'Terima tugas',
      description: 'Menerima serah terima tugas dari agen lain.',
      tags: ['handoff'],
    },
    {
      id: gs.id,
      name: gs.name,
      description: jobdesk || `${agent.role || agent.name} di Suki Office.`,
      tags: gs.tags,
    },
  ];
  const description = `${agent.role || agent.name}${agent.persona ? ` — ${agent.persona}` : ''}`.trim();
  return buildAgentCard(
    {
      id: agent.id,
      name: agent.name,
      description,
      version: version || '1.2.0',
      skills,
    },
    baseUrl
  );
}

const ALLOWED_PROTOCOL_BINDINGS = new Set(['JSONRPC', 'GRPC', 'HTTP+JSON']);
const SUPPORTED_PROTOCOL_VERSION = '1.0';

// Validasi Agent Card A2A v1.0.1 (field wajib). Field tambahan diabaikan.
function validateAgentCard(card) {
  const errors = [];
  if (!isPlainObject(card)) {
    errors.push('card must be a non-null object');
    return errors;
  }
  if (typeof card.name !== 'string' || !card.name.trim()) errors.push('name is required and must be a non-empty string');
  if (typeof card.description !== 'string' || !card.description.trim()) errors.push('description is required and must be a non-empty string');
  if (typeof card.version !== 'string' || !card.version.trim()) errors.push('version is required and must be a non-empty string');
  if (!Array.isArray(card.supportedInterfaces)) {
    errors.push('supportedInterfaces is required and must be an array');
  } else if (card.supportedInterfaces.length === 0) {
    errors.push('supportedInterfaces must be a non-empty array');
  } else {
    const primary = card.supportedInterfaces[0];
    if (!isPlainObject(primary)) {
      errors.push('supportedInterfaces[0] must be a non-null object');
    } else {
      if (typeof primary.url !== 'string' || !primary.url.trim()) errors.push('supportedInterfaces[0].url is required and must be a non-empty string');
      if (typeof primary.protocolBinding !== 'string' || !ALLOWED_PROTOCOL_BINDINGS.has(primary.protocolBinding)) errors.push('supportedInterfaces[0].protocolBinding must be one of JSONRPC, GRPC, HTTP+JSON');
      if (primary.protocolVersion !== SUPPORTED_PROTOCOL_VERSION) errors.push(`supportedInterfaces[0].protocolVersion must be "${SUPPORTED_PROTOCOL_VERSION}"`);
      if (primary.tenant !== undefined && typeof primary.tenant !== 'string') errors.push('supportedInterfaces[0].tenant must be a string when provided');
    }
  }
  if (!isPlainObject(card.capabilities)) {
    errors.push('capabilities is required and must be an object');
  } else {
    for (const f of ['streaming', 'pushNotifications', 'extendedAgentCard']) {
      if (card.capabilities[f] !== undefined && typeof card.capabilities[f] !== 'boolean') errors.push(`capabilities.${f} must be a boolean when provided`);
    }
    if (card.capabilities.extensions !== undefined && !Array.isArray(card.capabilities.extensions)) errors.push('capabilities.extensions must be an array when provided');
  }
  if (!Array.isArray(card.defaultInputModes) || card.defaultInputModes.length === 0) errors.push('defaultInputModes is required and must be a non-empty array of strings');
  else if (!card.defaultInputModes.every((m) => typeof m === 'string' && m.trim())) errors.push('defaultInputModes entries must all be non-empty strings');
  if (!Array.isArray(card.defaultOutputModes) || card.defaultOutputModes.length === 0) errors.push('defaultOutputModes is required and must be a non-empty array of strings');
  else if (!card.defaultOutputModes.every((m) => typeof m === 'string' && m.trim())) errors.push('defaultOutputModes entries must all be non-empty strings');
  if (!Array.isArray(card.skills)) {
    errors.push('skills is required and must be an array');
  } else if (card.skills.length === 0) {
    errors.push('skills must be a non-empty array');
  } else {
    card.skills.forEach((skill, idx) => {
      if (!isPlainObject(skill)) { errors.push(`skills[${idx}] must be a non-null object`); return; }
      if (typeof skill.id !== 'string' || !skill.id.trim()) errors.push(`skills[${idx}].id is required and must be a non-empty string`);
      if (typeof skill.name !== 'string' || !skill.name.trim()) errors.push(`skills[${idx}].name is required and must be a non-empty string`);
      if (typeof skill.description !== 'string' || !skill.description.trim()) errors.push(`skills[${idx}].description is required and must be a non-empty string`);
      if (!Array.isArray(skill.tags) || skill.tags.length === 0) errors.push(`skills[${idx}].tags is required and must be a non-empty array`);
      else if (!skill.tags.every((t) => typeof t === 'string' && t.trim())) errors.push(`skills[${idx}].tags entries must all be non-empty strings`);
    });
  }
  return errors;
}

// Factory handler A2A untuk server.js. deps: { agents, rulesById, version,
// askBrain, isStuck, storeChat, reportActivity, db }.
// Mengembalikan async (req, res) => true (selalu menangani request A2A).
function createSukiA2aHandler(deps) {
  const d = isPlainObject(deps) ? deps : {};
  const agents = Array.isArray(d.agents) ? d.agents : [];
  const rulesById = isPlainObject(d.rulesById) ? d.rulesById : {};
  const version = typeof d.version === 'string' && d.version ? d.version : '1.2.0';
  const askBrain = typeof d.askBrain === 'function' ? d.askBrain : null;
  const isStuck = typeof d.isStuck === 'function' ? d.isStuck : () => false;
  const storeChat = typeof d.storeChat === 'function' ? d.storeChat : () => {};
  const reportActivity = typeof d.reportActivity === 'function' ? d.reportActivity : () => Promise.resolve();
  const db = d.db || null;

  // Perkaya agen untuk buildAgentCard generik: description + version +
  // skills (baseUrl diisi per request dari header Host oleh handler).
  const enrichedAgents = agents.map((agent) => {
    const card = buildSukiAgentCard(agent, rulesById[agent.id], '', version);
    return { ...agent, description: card.description, version, skills: card.skills };
  });

  // Persistensi task ke db.js (throttle: persist bila state berubah, atau
  // artifact bertambah dan sudah >5 detik sejak persist terakhir, atau task
  // mencapai state terminal). Gagal persist tidak merusak task live.
  const persisted = new Map();
  function persistTask(task) {
    if (!db || typeof db.saveA2aTask !== 'function' || typeof db.saveA2aMessage !== 'function') return;
    const artifactCount = Array.isArray(task.artifacts) ? task.artifacts.length : 0;
    const now = Date.now();
    const terminal = TERMINAL_STATES.has(task.status.state);
    const prev = persisted.get(task.id);
    if (prev && prev.state === task.status.state && prev.artifacts === artifactCount && !terminal && now - prev.at < 5000) return;
    persisted.set(task.id, { state: task.status.state, artifacts: artifactCount, at: now });
    try {
      const firstUser = (task.history || []).find((m) => m.role === 'ROLE_USER');
      const inputText = firstUser ? extractTextFromMessage(firstUser) : '';
      const firstArtifact = (task.artifacts || [])[0];
      const resultText = firstArtifact ? extractTextFromMessage({ parts: firstArtifact.parts || [] }) : '';
      db.saveA2aTask({
        id: task.id,
        contextId: task.contextId,
        fromAgent: (task.metadata && task.metadata.fromAgent) || '',
        toAgent: (task.metadata && task.metadata.toAgent) || '',
        state: task.status.state,
        inputText,
        resultText,
      });
      for (const msg of task.history || []) {
        if (!msg.messageId) continue;
        db.saveA2aMessage({
          id: msg.messageId,
          taskId: task.id,
          contextId: task.contextId,
          role: msg.role === 'ROLE_AGENT' ? 'assistant' : 'user',
          agentId: msg.role === 'ROLE_AGENT'
            ? ((task.metadata && task.metadata.toAgent) || '')
            : ((task.metadata && task.metadata.fromAgent) || ''),
          text: extractTextFromMessage(msg),
          time: Date.now(),
        });
      }
    } catch (_err) {
      // Abaikan — persistensi gagal tidak boleh merusak task live.
    }
  }

  const taskStore = createTaskStore({ onTaskChange: persistTask });

  // Executor Suki: jalankan askBrain agen tujuan (streaming Dahono),
  // kirim tiap potongan sebagai artifactUpdate, simpan ke riwayat relay,
  // lapor ke papan MCP, dan tandai INPUT_REQUIRED bila agen mentok.
  async function sukiExecutor({ agent, message, task, onEvent }) {
    if (!askBrain) {
      throw new Error('askBrain belum dikonfigurasi di relay');
    }
    const inputText = extractTextFromMessage(message);
    try {
      storeChat({ messageId: message.messageId, agentId: agent.id, role: 'user', senderName: 'A2A', text: inputText, time: Date.now() });
    } catch (_e) { /* abaikan */ }

    const artifactId = crypto.randomUUID();
    // Streaming: tiap potongan dikirim sebagai artifactUpdate append:true;
    // potongan TERAKHIR ditandai lastChunk:true. Karena onChunk sinkron dan
    // potongan terakhir baru diketahui saat askBrain selesai, potongan
    // ditahan satu langkah (held) lalu dikirim saat potongan berikut tiba.
    let chain = Promise.resolve();
    let held = null;
    const emitChunk = (chunk, last) => {
      chain = chain.then(() => onEvent({
        artifactUpdate: {
          taskId: task.id,
          contextId: task.contextId,
          artifact: { artifactId, name: `Balasan ${agent.name}`, parts: [{ text: chunk }] },
          append: true,
          lastChunk: last,
        },
      }));
    };

    const reply = await askBrain(agent, inputText, (chunk) => {
      if (typeof chunk !== 'string' || !chunk) return;
      if (held !== null) emitChunk(held, false);
      held = chunk;
    });
    await chain;
    if (held !== null) {
      await onEvent({
        artifactUpdate: {
          taskId: task.id,
          contextId: task.contextId,
          artifact: { artifactId, name: `Balasan ${agent.name}`, parts: [{ text: held }] },
          append: true,
          lastChunk: true,
        },
      });
    } else {
      // Non-stream (tanpa chunk): satu artifact penuh.
      await onEvent({
        artifactUpdate: {
          taskId: task.id,
          contextId: task.contextId,
          artifact: { artifactId, name: `Balasan ${agent.name}`, parts: [{ text: reply }] },
          append: false,
          lastChunk: true,
        },
      });
    }

    try {
      storeChat({ messageId: `a2a-${task.id}`, agentId: agent.id, role: 'assistant', senderName: agent.name, text: reply, time: Date.now() });
    } catch (_e) { /* abaikan */ }
    try {
      reportActivity(agent.id, `Menjawab via A2A: ${reply}`).catch(() => {});
    } catch (_e) { /* abaikan */ }

    // Agen mentok → INPUT_REQUIRED + status.message berisi pertanyaan agen.
    if (isStuck(reply)) {
      await onEvent({
        statusUpdate: {
          taskId: task.id,
          contextId: task.contextId,
          status: {
            state: TASK_STATES.INPUT_REQUIRED,
            timestamp: new Date().toISOString(),
            message: {
              messageId: crypto.randomUUID(),
              role: 'ROLE_AGENT',
              parts: [{ text: reply }],
              contextId: task.contextId,
              taskId: task.id,
            },
          },
        },
      });
    }
  }

  const inner = createHttpHandler({
    agents: enrichedAgents,
    taskStore,
    executor: sukiExecutor,
    hubVersion: version,
  });

  return async function sukiA2aHttpHandler(req, res) {
    const handled = await inner(req, res);
    if (!handled && !res.headersSent) {
      // Jalur tidak dikenal (mis. /a2aXYZ) — jawab 404, jangan gantung.
      // Guard headersSent: jangan pernah menulis dua kali.
      res.writeHead(404, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify({ error: 'A2A: endpoint tidak dikenal' }));
    }
    return true;
  };
}

module.exports = {
  TASK_STATES,
  TERMINAL_STATES,
  INTERRUPTED_STATES,
  ERROR_CODES,
  A2AError,
  isTerminalState,
  isInterruptedState,
  buildAgentCard,
  buildSukiAgentCard,
  validateAgentCard,
  cardEtag,
  createTaskStore,
  handleJsonRpc,
  createHttpHandler,
  createSukiA2aHandler,
  mockExecutor
};
