/* Ma tournée — Custom Lovelace Card (bundled local Leaflet 1.9.4) */

const STATIC_BASE = "/ma_tournee_static";
const LEAFLET_JS = `${STATIC_BASE}/vendor/leaflet.js`;
const LEAFLET_CSS = `${STATIC_BASE}/vendor/leaflet.css`;

const KIND_COLORS = {
  livraison: "#4CAF50",
  delivery: "#4CAF50",
  retrait: "#29B6F6",
  pickup: "#29B6F6",
  "pick-up": "#29B6F6",
  pause: "#AB47BC",
  break: "#AB47BC",
};

const I18N = {
  fr: {
    title: "Ma tournée",
    onTour: "En tournée",
    onTourManual: "En tournée (manuelle)",
    idle: "Pas de tournée en cours",
    start: "Démarrer",
    addStop: "Ajouter un arrêt",
    end: "Terminer",
    confirmEnd: "Confirmer la fin ?",
    cancel: "Annuler",
    save: "Enregistrer",
    exportGpx: "GPX",
    km: "km",
    stops: "arrêts",
    tours: "tournées",
    tips: "pourboires",
    duration: "dehors",
    stopsPerHour: "arrêts/h",
    tipsPerHour: "/h",
    today: "Aujourd'hui",
    week: "Semaine",
    month: "Mois",
    kind: "Type",
    namePlaceholder: "Client ou n° de commande",
    notePlaceholder: "Note (étage, code…)",
    tipPlaceholder: "Pourboire",
    kinds: ["Livraison", "Retrait", "Pause", "Autre"],
    noMapData: "Aucune trace GPS enregistrée pour cette tournée.",
    activeRoute: "Tournée en cours",
    lastRoute: "Dernière tournée",
    loading: "Chargement…",
    errorPrefix: "Erreur : ",
    startMarker: "Départ",
    goal: "Objectif du jour",
    reached: "Objectif atteint, bravo !",
    last7: "Pourboires des 7 derniers jours",
    autoStopsOn: "Arrêts auto : ON",
    autoStopsOff: "Arrêts auto : OFF",
  },
  en: {
    title: "Ma tournée",
    onTour: "On tour",
    onTourManual: "On tour (manual)",
    idle: "No active tour",
    start: "Start tour",
    addStop: "Add stop",
    end: "End tour",
    confirmEnd: "Confirm end?",
    cancel: "Cancel",
    save: "Save",
    exportGpx: "GPX",
    km: "km",
    stops: "stops",
    tours: "tours",
    tips: "tips",
    duration: "out",
    stopsPerHour: "stops/h",
    tipsPerHour: "/h",
    today: "Today",
    week: "Week",
    month: "Month",
    kind: "Kind",
    namePlaceholder: "Customer or order #",
    notePlaceholder: "Note (floor, door code…)",
    tipPlaceholder: "Tip",
    kinds: ["Delivery", "Pick-up", "Break", "Other"],
    noMapData: "No GPS track recorded for this tour yet.",
    activeRoute: "Active tour",
    lastRoute: "Last tour",
    loading: "Loading…",
    errorPrefix: "Error: ",
    startMarker: "Start",
    goal: "Today's goal",
    reached: "Goal reached, well done!",
    last7: "Tips over the last 7 days",
    autoStopsOn: "Auto stops: ON",
    autoStopsOff: "Auto stops: OFF",
  },
};

function escapeHtml(value) {
  return String(value ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function loadLeaflet() {
  if (window.L) {
    return Promise.resolve(window.L);
  }
  if (!window.__maTourneeLeafletPromise) {
    window.__maTourneeLeafletPromise = new Promise((resolve, reject) => {
      const script = document.createElement("script");
      script.src = LEAFLET_JS;
      script.async = true;
      script.onload = () => resolve(window.L);
      script.onerror = () => reject(new Error("Failed to load local Leaflet bundle"));
      document.head.appendChild(script);
    });
  }
  return window.__maTourneeLeafletPromise;
}

function formatElapsed(isoStart) {
  if (!isoStart) return "00:00";
  const startMs = Date.parse(isoStart);
  if (Number.isNaN(startMs)) return "00:00";
  const sec = Math.max(0, Math.floor((Date.now() - startMs) / 1000));
  const h = Math.floor(sec / 3600);
  const m = Math.floor((sec % 3600) / 60);
  const s = sec % 60;
  const pad = (n) => String(n).padStart(2, "0");
  return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`;
}

function formatDuration(minutes) {
  const m = Math.max(0, Math.round(Number(minutes) || 0));
  if (m < 60) return `${m} min`;
  const h = Math.floor(m / 60);
  const rem = m % 60;
  return `${h}h${String(rem).padStart(2, "0")}`;
}

function formatMoney(amount, currency) {
  const n = Number(amount) || 0;
  const formatted = n.toLocaleString("fr-FR", {
    minimumFractionDigits: Number.isInteger(n) ? 0 : 2,
    maximumFractionDigits: 2,
  });
  // « EUR/h » → « €/h », « EUR » → « € ».
  const unit = String(currency || "").replace(/^EUR/, "€").replace(/^USD/, "$").replace(/^GBP/, "£");
  return unit ? `${formatted} ${unit}` : formatted;
}

class MaTourneeCard extends HTMLElement {
  constructor() {
    super();
    this.attachShadow({ mode: "open" });
    this._config = {};
    this._hass = null;
    this._data = null;
    this._period = "today";
    this._showStopForm = false;
    this._confirmEnd = false;
    this._selectedKind = null;
    this._busy = false;
    this._error = "";
    this._map = null;
    this._mapLayerGroup = null;
    this._mapSignature = "";
    this._timerId = null;
    this._lastFetchMs = 0;
    this._lastEntitySig = "";
    this._mounted = false;
  }

  static getStubConfig() {
    return {
      title: "Ma tournée",
      show_map: true,
      map_height: 240,
    };
  }

  static getConfigForm() {
    return {
      schema: [
        { name: "title", selector: { text: {} } },
        { name: "show_map", selector: { boolean: {} } },
        { name: "map_height", selector: { number: { min: 140, max: 500, step: 20, unit_of_measurement: "px", mode: "box" } } },
        { name: "config_entry_id", selector: { text: {} } },
      ],
    };
  }

  getGridOptions() {
    return { columns: 12, min_columns: 6, rows: "auto" };
  }

  setConfig(config) {
    this._config = {
      title: "",
      config_entry_id: "",
      show_map: true,
      map_height: 240,
      ...config,
    };
    this._renderShell();
    this._fetchTours(true);
  }

  set hass(hass) {
    this._hass = hass;
    const sig = this._entitySignature(hass);
    const now = Date.now();
    if (sig !== this._lastEntitySig || now - this._lastFetchMs > 30000) {
      this._lastEntitySig = sig;
      this._fetchTours(false);
    }
  }

  getCardSize() {
    return this._config.show_map === false ? 5 : 8;
  }

  connectedCallback() {
    this._mounted = true;
    this._renderShell();
    this._timerId = window.setInterval(() => this._updateChrono(), 1000);
    if (this._hass) {
      this._fetchTours(true);
    }
  }

  disconnectedCallback() {
    this._mounted = false;
    if (this._timerId) {
      window.clearInterval(this._timerId);
      this._timerId = null;
    }
    this._destroyMap();
  }

  _lang() {
    const lang = (this._hass?.language || navigator.language || "fr").toLowerCase();
    return lang.startsWith("fr") ? "fr" : "en";
  }

  _t() {
    return I18N[this._lang()];
  }

  _currency() {
    return this._hass?.config?.currency || "";
  }

  _entitySignature(hass) {
    if (!hass?.states) return "";
    const parts = [];
    for (const [eid, state] of Object.entries(hass.states)) {
      if (
        eid.includes("tournee") ||
        eid.includes("objectif") ||
        eid.includes("arrets_") ||
        eid.includes("pourboires_")
      ) {
        parts.push(`${eid}:${state.state}:${state.last_updated}`);
      }
    }
    return parts.join("|");
  }

  _serviceData(extra = {}) {
    const payload = { ...extra };
    if (this._config.config_entry_id) {
      payload.config_entry_id = this._config.config_entry_id;
    }
    return payload;
  }

  async _callService(service, data = {}, returnResponse = false) {
    if (!this._hass) return null;
    const msg = {
      type: "call_service",
      domain: "ma_tournee",
      service,
      service_data: this._serviceData(data),
    };
    if (returnResponse) {
      msg.return_response = true;
    }
    const res = await this._hass.callWS(msg);
    return res?.response ?? res;
  }

  async _fetchTours(force) {
    if (!this._hass || !this._mounted) return;
    if (!force && Date.now() - this._lastFetchMs < 1500) return;
    this._lastFetchMs = Date.now();
    try {
      const resp = await this._callService("get_tours", { limit: 40 }, true);
      if (resp) {
        this._data = resp;
        this._error = "";
        this._renderContent();
      }
    } catch (err) {
      this._error = err?.message || String(err);
      this._renderContent();
    }
  }

  async _handleStart() {
    if (this._busy) return;
    this._busy = true;
    this._renderContent();
    try {
      await this._callService("start_tour", {}, false);
      this._error = "";
      await this._fetchTours(true);
    } catch (err) {
      this._error = err?.message || String(err);
    } finally {
      this._busy = false;
      this._renderContent();
    }
  }

  async _handleEnd() {
    if (this._busy) return;
    if (!this._confirmEnd) {
      this._confirmEnd = true;
      this._renderContent();
      return;
    }
    this._busy = true;
    this._confirmEnd = false;
    this._renderContent();
    try {
      await this._callService("end_tour", {}, false);
      this._error = "";
      await this._fetchTours(true);
    } catch (err) {
      this._error = err?.message || String(err);
    } finally {
      this._busy = false;
      this._renderContent();
    }
  }

  async _handleSaveStop() {
    if (this._busy) return;
    const root = this.shadowRoot;
    const nameEl = root.getElementById("mt-stop-name");
    const noteEl = root.getElementById("mt-stop-note");
    const tipEl = root.getElementById("mt-stop-tip");
    const t = this._t();
    const payload = { kind: this._selectedKind || t.kinds[0] };
    const name = nameEl ? nameEl.value.trim() : "";
    const note = noteEl ? noteEl.value.trim() : "";
    const tipRaw = tipEl ? tipEl.value.trim().replace(",", ".") : "";
    if (name) payload.name = name;
    if (note) payload.note = note;
    if (tipRaw) {
      const parsed = Number.parseFloat(tipRaw);
      if (!Number.isNaN(parsed) && parsed >= 0) {
        payload.tip = parsed;
      }
    }
    this._busy = true;
    this._renderContent();
    try {
      await this._callService("add_stop", payload, false);
      this._showStopForm = false;
      this._error = "";
      await this._fetchTours(true);
    } catch (err) {
      this._error = err?.message || String(err);
    } finally {
      this._busy = false;
      this._renderContent();
    }
  }

  async _handleExportGpx() {
    if (this._busy) return;
    this._busy = true;
    this._renderContent();
    try {
      const resp = await this._callService("export_gpx", {}, true);
      if (resp?.gpx) {
        const blob = new Blob([resp.gpx], { type: "application/gpx+xml" });
        const url = URL.createObjectURL(blob);
        const link = document.createElement("a");
        link.href = url;
        link.download = resp.filename || "ma-tournee.gpx";
        document.body.appendChild(link);
        link.click();
        link.remove();
        window.setTimeout(() => URL.revokeObjectURL(url), 1000);
      }
      this._error = "";
    } catch (err) {
      this._error = err?.message || String(err);
    } finally {
      this._busy = false;
      this._renderContent();
    }
  }

  _updateChrono() {
    const el = this.shadowRoot?.getElementById("mt-chrono");
    if (el && this._data?.current?.start) {
      el.textContent = formatElapsed(this._data.current.start);
    }
  }

  _renderShell() {
    if (this.shadowRoot.getElementById("mt-card")) return;
    this.shadowRoot.innerHTML = `
      <link rel="stylesheet" href="${LEAFLET_CSS}" />
      <style>
        :host {
          display: block;
          --mt-accent: #d9480f;
          --mt-accent-text: #ffffff;
          --mt-danger: #ef5350;
          --mt-success: #4caf50;
          --mt-surface: var(--secondary-background-color, rgba(127, 127, 127, 0.1));
          --mt-border: var(--divider-color, rgba(127, 127, 127, 0.2));
        }
        ha-card {
          padding: 16px;
          overflow: hidden;
        }
        button,
        input {
          font-family: inherit;
        }
        .mt-hero {
          margin: -16px -16px 16px;
          padding: 18px;
          color: #fff;
          background: linear-gradient(135deg, #e8562a, #c22a66);
        }
        .mt-hero.idle {
          background: linear-gradient(135deg, #5b5470, #2f2a44);
        }
        .mt-hero .mt-title,
        .mt-hero .mt-badge.active,
        .mt-hero .mt-badge,
        .mt-hero .mt-chrono {
          color: #fff;
        }
        .mt-hero .mt-badge.active .mt-dot,
        .mt-hero .mt-badge .mt-dot {
          background: #fff;
          box-shadow: 0 0 0 4px rgba(255, 255, 255, 0.28);
        }
        .mt-hero .mt-stat {
          background: rgba(255, 255, 255, 0.17);
        }
        .mt-hero .mt-stat-val,
        .mt-hero .mt-stat-lbl {
          color: #fff;
        }
        .mt-hero .mt-live-grid,
        .mt-hero .mt-header:last-child {
          margin-bottom: 0;
        }
        .mt-sub {
          font-size: 0.95rem;
          font-weight: 700;
          margin: 4px 0 8px;
        }
        .mt-sub,
        .mt-goal-row {
          color: var(--primary-text-color);
        }
        .mt-goal {
          margin-bottom: 14px;
        }
        .mt-goal-row {
          display: flex;
          justify-content: space-between;
          font-size: 0.88rem;
          margin: 8px 0 5px;
          font-variant-numeric: tabular-nums;
        }
        .mt-goal-bar {
          height: 9px;
          border-radius: 9px;
          overflow: hidden;
          background: var(--mt-border);
        }
        .mt-goal-bar i {
          display: block;
          height: 100%;
          border-radius: 9px;
          background: var(--mt-accent);
        }
        .mt-goal-bar.done i {
          background: var(--mt-success);
        }
        .mt-days {
          display: flex;
          gap: 8px;
          align-items: flex-end;
          margin: 10px 0 14px;
        }
        .mt-day {
          flex: 1;
          text-align: center;
          font-size: 0.76rem;
          color: var(--secondary-text-color);
        }
        .mt-day b {
          display: block;
          font-size: 0.78rem;
          color: var(--primary-text-color);
          min-height: 1.2em;
        }
        .mt-day i {
          display: block;
          margin: 3px auto 5px;
          width: 100%;
          max-width: 30px;
          min-height: 3px;
          border-radius: 7px 7px 3px 3px;
          background: linear-gradient(180deg, #e8562a, #c22a66);
        }
        .mt-header {
          display: flex;
          align-items: center;
          justify-content: space-between;
          gap: 12px;
          margin-bottom: 12px;
        }
        .mt-title-wrap {
          display: flex;
          flex-direction: column;
          gap: 4px;
        }
        .mt-title {
          font-size: 1.25rem;
          font-weight: 700;
          color: var(--primary-text-color);
        }
        .mt-badge {
          display: inline-flex;
          align-items: center;
          gap: 6px;
          font-size: 0.78rem;
          font-weight: 600;
          color: var(--secondary-text-color);
        }
        .mt-badge.active {
          color: var(--mt-accent);
        }
        .mt-dot {
          width: 8px;
          height: 8px;
          border-radius: 50%;
          background: var(--secondary-text-color);
        }
        .mt-badge.active .mt-dot {
          background: var(--mt-accent);
          box-shadow: 0 0 0 4px rgba(255, 159, 67, 0.25);
        }
        .mt-chrono {
          font-size: 2.1rem;
          line-height: 1;
          font-weight: 700;
          font-variant-numeric: tabular-nums;
          color: var(--mt-accent);
        }
        .mt-live-grid {
          display: grid;
          grid-template-columns: repeat(3, 1fr);
          gap: 8px;
          margin-bottom: 12px;
        }
        .mt-stat {
          background: var(--mt-surface);
          border-radius: 16px;
          padding: 12px;
          display: flex;
          flex-direction: column;
          gap: 2px;
        }
        .mt-stat-val {
          font-size: 1.05rem;
          font-weight: 700;
          color: var(--primary-text-color);
        }
        .mt-stat-lbl {
          font-size: 0.8rem;
          color: var(--secondary-text-color);
        }
        .mt-actions {
          display: flex;
          flex-wrap: wrap;
          gap: 8px;
          margin-bottom: 12px;
        }
        .mt-btn {
          flex: 1 1 auto;
          min-height: 46px;
          border: none;
          border-radius: 14px;
          padding: 8px 14px;
          font-size: 0.88rem;
          font-weight: 600;
          cursor: pointer;
          background: var(--mt-surface);
          color: var(--primary-text-color);
          transition: opacity 0.15s ease;
        }
        .mt-btn:disabled {
          opacity: 0.55;
          cursor: default;
        }
        .mt-btn.primary {
          background: var(--mt-accent);
          color: var(--mt-accent-text);
        }
        .mt-btn.danger {
          background: rgba(239, 83, 80, 0.16);
          color: var(--mt-danger);
        }
        .mt-btn.compact {
          flex: 0 0 auto;
        }
        .mt-form {
          background: var(--mt-surface);
          border-radius: 12px;
          padding: 12px;
          margin-bottom: 12px;
          display: flex;
          flex-direction: column;
          gap: 8px;
        }
        .mt-pills {
          display: flex;
          flex-wrap: wrap;
          gap: 6px;
        }
        .mt-pill {
          border: 1px solid var(--mt-border);
          background: transparent;
          color: var(--primary-text-color);
          border-radius: 999px;
          padding: 5px 12px;
          font-size: 0.8rem;
          font-weight: 600;
          cursor: pointer;
        }
        .mt-pill.selected {
          background: var(--mt-accent);
          color: var(--mt-accent-text);
          border-color: var(--mt-accent);
        }
        .mt-input {
          width: 100%;
          box-sizing: border-box;
          border: 1px solid var(--mt-border);
          border-radius: 8px;
          padding: 8px 10px;
          font-size: 0.88rem;
          background: var(--card-background-color, transparent);
          color: var(--primary-text-color);
        }
        .mt-map-wrap {
          margin-bottom: 12px;
          border-radius: 12px;
          overflow: hidden;
          border: 1px solid var(--mt-border);
          position: relative;
        }
        .mt-map-label {
          position: absolute;
          top: 8px;
          /* À droite : les boutons de zoom occupent le coin gauche. */
          right: 8px;
          z-index: 450;
          background: rgba(11, 15, 20, 0.78);
          color: #e6edf3;
          font-size: 0.72rem;
          font-weight: 600;
          padding: 4px 8px;
          border-radius: 999px;
          pointer-events: none;
        }
        .mt-map {
          width: 100%;
          background: #141a22;
        }
        .mt-map-empty {
          padding: 18px 12px;
          text-align: center;
          font-size: 0.84rem;
          color: var(--secondary-text-color);
          background: var(--mt-surface);
        }
        .mt-tabs {
          display: flex;
          gap: 6px;
          margin-bottom: 10px;
        }
        .mt-kpi-grid {
          display: grid;
          grid-template-columns: repeat(3, 1fr);
          gap: 8px;
        }
        .mt-error {
          color: var(--mt-danger);
          font-size: 0.82rem;
          margin-bottom: 10px;
        }
      </style>
      <ha-card id="mt-card">
        <div id="mt-top"></div>
        <div id="mt-map-section"></div>
        <div id="mt-bottom"></div>
      </ha-card>
    `;
  }

  _displayedTrip() {
    if (!this._data) return null;
    if (this._data.current) {
      return { trip: this._data.current, isCurrent: true };
    }
    if (Array.isArray(this._data.history) && this._data.history.length > 0) {
      return { trip: this._data.history[0], isCurrent: false };
    }
    return null;
  }

  _renderContent() {
    if (!this._mounted) return;
    this._renderShell();
    const t = this._t();
    const cur = this._data?.current || null;
    const currency = this._currency();
    const title = this._config.title || t.title;
    const topEl = this.shadowRoot.getElementById("mt-top");
    const bottomEl = this.shadowRoot.getElementById("mt-bottom");

    if (!this._data) {
      topEl.innerHTML = `
        <div class="mt-header">
          <div class="mt-title">${escapeHtml(title)}</div>
        </div>
        ${this._error ? `<div class="mt-error">${escapeHtml(t.errorPrefix + this._error)}</div>` : ""}
        <div class="mt-map-empty">${escapeHtml(t.loading)}</div>
      `;
      bottomEl.innerHTML = "";
      return;
    }

    const badgeText = cur
      ? this._data.manual
        ? t.onTourManual
        : t.onTour
      : t.idle;

    const liveHtml = cur
      ? `
        <div class="mt-live-grid">
          <div class="mt-stat">
            <span class="mt-stat-val">${Number(cur.distance_km || 0).toLocaleString("fr-FR", { minimumFractionDigits: 1, maximumFractionDigits: 1 })}</span>
            <span class="mt-stat-lbl">${escapeHtml(t.km)}</span>
          </div>
          <div class="mt-stat">
            <span class="mt-stat-val">${Number(cur.stops || 0)}</span>
            <span class="mt-stat-lbl">${escapeHtml(t.stops)}</span>
          </div>
          <div class="mt-stat">
            <span class="mt-stat-val">${escapeHtml(formatMoney(cur.tips || 0, currency))}</span>
            <span class="mt-stat-lbl">${escapeHtml(t.tips)}</span>
          </div>
        </div>
      `
      : "";

    const activeKind = this._selectedKind || t.kinds[0];
    const formHtml = this._showStopForm
      ? `
        <div class="mt-form">
          <div class="mt-pills">
            ${t.kinds
              .map(
                (k) =>
                  `<button class="mt-pill ${k === activeKind ? "selected" : ""}" data-kind="${escapeHtml(k)}">${escapeHtml(k)}</button>`
              )
              .join("")}
          </div>
          <input id="mt-stop-name" class="mt-input" type="text" placeholder="${escapeHtml(t.namePlaceholder)}" />
          <input id="mt-stop-note" class="mt-input" type="text" placeholder="${escapeHtml(t.notePlaceholder)}" />
          <input id="mt-stop-tip" class="mt-input" type="number" min="0" step="0.5" placeholder="${escapeHtml(t.tipPlaceholder)}${currency ? ` (${escapeHtml(currency)})` : ""}" />
          <div class="mt-actions" style="margin-bottom:0">
            <button id="mt-save-stop" class="mt-btn primary" ${this._busy ? "disabled" : ""}>${escapeHtml(t.save)}</button>
            <button id="mt-cancel-stop" class="mt-btn">${escapeHtml(t.cancel)}</button>
          </div>
        </div>
      `
      : "";

    const displayed = this._displayedTrip();
    const gpxButton = displayed
      ? `<button id="mt-gpx" class="mt-btn compact" ${this._busy ? "disabled" : ""}>⬇ ${escapeHtml(t.exportGpx)}</button>`
      : "";
    const autoStopsEnabled = this._data?.auto_stops !== false;
    const autoStopsButton = `<button id="mt-auto-stops" class="mt-btn compact" ${this._busy ? "disabled" : ""}>${autoStopsEnabled ? "📍" : "✋"} ${escapeHtml(autoStopsEnabled ? t.autoStopsOn : t.autoStopsOff)}</button>`;

    const actionsHtml = cur
      ? `
        <div class="mt-actions">
          <button id="mt-toggle-stop" class="mt-btn primary" ${this._busy ? "disabled" : ""}>＋ ${escapeHtml(t.addStop)}</button>
          <button id="mt-end" class="mt-btn danger" ${this._busy ? "disabled" : ""}>■ ${escapeHtml(this._confirmEnd ? t.confirmEnd : t.end)}</button>
          ${autoStopsButton}
          ${gpxButton}
        </div>
      `
      : `
        <div class="mt-actions">
          <button id="mt-start" class="mt-btn primary" ${this._busy ? "disabled" : ""}>▶ ${escapeHtml(t.start)}</button>
          <button id="mt-toggle-stop" class="mt-btn" ${this._busy ? "disabled" : ""}>＋ ${escapeHtml(t.addStop)}</button>
          ${autoStopsButton}
          ${gpxButton}
        </div>
      `;

    topEl.innerHTML = `
      <div class="mt-hero ${cur ? "" : "idle"}">
      <div class="mt-header">
        <div class="mt-title-wrap">
          <div class="mt-title">${escapeHtml(title)}</div>
          <div class="mt-badge ${cur ? "active" : ""}">
            <span class="mt-dot"></span>
            <span>${escapeHtml(badgeText)}</span>
          </div>
        </div>
        ${cur ? `<div id="mt-chrono" class="mt-chrono">${escapeHtml(formatElapsed(cur.start))}</div>` : ""}
      </div>
      ${liveHtml}
      </div>
      ${this._error ? `<div class="mt-error">${escapeHtml(t.errorPrefix + this._error)}</div>` : ""}
      ${actionsHtml}
      ${formHtml}
    `;

    this._bindTopEvents();
    this._renderMap(displayed);

    const kpi = this._data[this._period] || {};
    const hours = (Number(kpi.minutes) || 0) / 60;
    const stopsPerH = hours >= 1 / 60 ? ((Number(kpi.stops) || 0) / hours).toFixed(1) : "—";
    const tipsPerH =
      hours >= 1 / 60 ? formatMoney(((Number(kpi.tips) || 0) / hours).toFixed(2), `${currency}${t.tipsPerHour}`) : "—";

    bottomEl.innerHTML = `
      ${this._goalsHtml(t, currency)}
      ${this._daysHtml(t, currency)}
      <div class="mt-tabs">
        ${["today", "week", "month"]
          .map(
            (p) =>
              `<button class="mt-pill ${this._period === p ? "selected" : ""}" data-period="${p}">${escapeHtml(t[p])}</button>`
          )
          .join("")}
      </div>
      <div class="mt-kpi-grid">
        <div class="mt-stat">
          <span class="mt-stat-val">${Number(kpi.distance_km || 0).toLocaleString("fr-FR", { minimumFractionDigits: 1, maximumFractionDigits: 1 })}</span>
          <span class="mt-stat-lbl">${escapeHtml(t.km)}</span>
        </div>
        <div class="mt-stat">
          <span class="mt-stat-val">${escapeHtml(formatDuration(kpi.minutes || 0))}</span>
          <span class="mt-stat-lbl">${escapeHtml(t.duration)}</span>
        </div>
        <div class="mt-stat">
          <span class="mt-stat-val">${Number(kpi.stops || 0)}</span>
          <span class="mt-stat-lbl">${escapeHtml(t.stops)}</span>
        </div>
        <div class="mt-stat">
          <span class="mt-stat-val">${Number(kpi.tours || 0)}</span>
          <span class="mt-stat-lbl">${escapeHtml(t.tours)}</span>
        </div>
        <div class="mt-stat">
          <span class="mt-stat-val">${escapeHtml(formatMoney(kpi.tips || 0, currency))}</span>
          <span class="mt-stat-lbl">${escapeHtml(t.tips)}</span>
        </div>
        <div class="mt-stat">
          <span class="mt-stat-val">${escapeHtml(stopsPerH)}</span>
          <span class="mt-stat-lbl">${escapeHtml(t.stopsPerHour)}${tipsPerH && tipsPerH !== "—" ? ` · ${escapeHtml(tipsPerH)}` : ""}</span>
        </div>
      </div>
    `;

    bottomEl.querySelectorAll("[data-period]").forEach((btn) => {
      btn.addEventListener("click", () => {
        this._period = btn.getAttribute("data-period");
        this._renderContent();
      });
    });
  }

  /* Valeur d'une entité « number » de l'intégration, retrouvée par son rôle. */
  _goal(key) {
    const entry = Object.values(this._hass?.entities || {}).find(
      (e) => e.platform === "ma_tournee" && e.translation_key === key
    );
    return Number(this._hass?.states?.[entry?.entity_id]?.state) || 0;
  }

  _goalsHtml(t, currency) {
    const today = this._data.today || {};
    const rows = [
      [t.tips, Number(today.tips) || 0, this._goal("objectif_pourboires"), (v) => formatMoney(v, currency)],
      [t.stops, Number(today.stops) || 0, this._goal("objectif_arrets"), (v) => String(v)],
    ].filter(([, , goal]) => goal > 0);
    if (!rows.length) return "";
    const all = rows.every(([, value, goal]) => value >= goal);
    return `<div class="mt-goal"><div class="mt-sub">${escapeHtml(all ? t.reached : t.goal)}</div>${rows
      .map(
        ([label, value, goal, fmt]) =>
          `<div class="mt-goal-row"><span>${escapeHtml(label)}</span><b>${escapeHtml(fmt(value))} / ${escapeHtml(fmt(goal))}</b></div>` +
          `<div class="mt-goal-bar ${value >= goal ? "done" : ""}"><i style="width:${Math.min(100, (100 * value) / goal)}%"></i></div>`
      )
      .join("")}</div>`;
  }

  _daysHtml(t, currency) {
    const history = Array.isArray(this._data.history) ? this._data.history : [];
    if (!history.length) return "";
    const key = (d) => new Date(d).toDateString();
    const sums = {};
    for (const trip of [...history, this._data.current].filter(Boolean)) {
      sums[key(trip.start)] = (sums[key(trip.start)] || 0) + (Number(trip.tips) || 0);
    }
    const days = [...Array(7)].map((_, i) => {
      const d = new Date();
      d.setDate(d.getDate() - 6 + i);
      return { label: d.toLocaleDateString(this._lang(), { weekday: "short" }).replace(".", ""), value: sums[d.toDateString()] || 0 };
    });
    const max = Math.max(...days.map((d) => d.value));
    if (max <= 0) return "";
    return `<div class="mt-sub">${escapeHtml(t.last7)}</div><div class="mt-days">${days
      .map(
        (d) =>
          `<div class="mt-day"><b>${d.value ? escapeHtml(formatMoney(Math.round(d.value * 10) / 10, currency)) : ""}</b><i style="height:${Math.round((64 * d.value) / max)}px"></i>${escapeHtml(d.label)}</div>`
      )
      .join("")}</div>`;
  }

  _bindTopEvents() {
    const root = this.shadowRoot;
    const startBtn = root.getElementById("mt-start");
    if (startBtn) startBtn.addEventListener("click", () => this._handleStart());

    const endBtn = root.getElementById("mt-end");
    if (endBtn) endBtn.addEventListener("click", () => this._handleEnd());

    const toggleStop = root.getElementById("mt-toggle-stop");
    if (toggleStop) {
      toggleStop.addEventListener("click", () => {
        this._showStopForm = !this._showStopForm;
        this._confirmEnd = false;
        this._renderContent();
      });
    }

    const saveStop = root.getElementById("mt-save-stop");
    if (saveStop) saveStop.addEventListener("click", () => this._handleSaveStop());

    const cancelStop = root.getElementById("mt-cancel-stop");
    if (cancelStop) {
      cancelStop.addEventListener("click", () => {
        this._showStopForm = false;
        this._renderContent();
      });
    }

    const gpxBtn = root.getElementById("mt-gpx");
    if (gpxBtn) gpxBtn.addEventListener("click", () => this._handleExportGpx());

    const autoStopsBtn = root.getElementById("mt-auto-stops");
    if (autoStopsBtn) {
      autoStopsBtn.addEventListener("click", async () => {
        if (!this._hass || this._busy) return;
        const next = this._data?.auto_stops === false;
        this._busy = true;
        this._error = "";
        this._renderContent();
        try {
          const payload = { enabled: next };
          if (this._config.config_entry_id) payload.config_entry_id = this._config.config_entry_id;
          await this._hass.callService("ma_tournee", "set_auto_stops", payload);
          await this._fetchTours(true);
        } catch (err) {
          this._error = err?.message || String(err);
        } finally {
          this._busy = false;
          this._renderContent();
        }
      });
    }

    root.querySelectorAll("[data-kind]").forEach((btn) => {
      btn.addEventListener("click", () => {
        this._selectedKind = btn.getAttribute("data-kind");
        this._renderContent();
      });
    });
  }

  _destroyMap() {
    if (this._map) {
      this._map.remove();
      this._map = null;
      this._mapLayerGroup = null;
      this._mapSignature = "";
    }
  }

  async _renderMap(displayed) {
    const section = this.shadowRoot.getElementById("mt-map-section");
    if (!section) return;
    if (this._config.show_map === false) {
      this._destroyMap();
      section.innerHTML = "";
      return;
    }

    const t = this._t();
    const trip = displayed?.trip || null;
    const track = Array.isArray(trip?.track) ? trip.track : [];
    const stops = (Array.isArray(trip?.deliveries) ? trip.deliveries : []).filter(
      (s) => s && s.latitude != null && s.longitude != null
    );
    const hasStart = trip && trip.start_lat != null && trip.start_lon != null;
    const hasPoints = track.length > 0 || stops.length > 0 || hasStart;

    if (!hasPoints) {
      this._destroyMap();
      section.innerHTML = `<div class="mt-map-wrap"><div class="mt-map-empty">${escapeHtml(t.noMapData)}</div></div>`;
      return;
    }

    const sig = JSON.stringify({
      s: trip.start,
      e: trip.end,
      tl: track.length,
      sl: stops.length,
      h: this._config.map_height,
    });
    if (sig === this._mapSignature && this._map) {
      return;
    }

    const label = displayed.isCurrent ? t.activeRoute : t.lastRoute;
    const height = Math.max(160, Math.min(500, Number(this._config.map_height) || 240));
    if (!section.querySelector("#mt-leaflet-map")) {
      section.innerHTML = `
        <div class="mt-map-wrap">
          <div id="mt-map-label" class="mt-map-label">${escapeHtml(label)}</div>
          <div id="mt-leaflet-map" class="mt-map" style="height:${height}px"></div>
        </div>
      `;
    } else {
      const lbl = section.querySelector("#mt-map-label");
      if (lbl) lbl.textContent = label;
    }

    try {
      const L = await loadLeaflet();
      if (!this._mounted) return;
      const container = section.querySelector("#mt-leaflet-map");
      if (!container) return;

      if (!this._map) {
        this._map = L.map(container, {
          zoomControl: true,
          attributionControl: true,
        });
        L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
          maxZoom: 19,
          // Sans en-tête Referer, OpenStreetMap renvoie une image « Access blocked ».
          referrerPolicy: "strict-origin-when-cross-origin",
          attribution: "&copy; OpenStreetMap",
        }).addTo(this._map);
        this._mapLayerGroup = L.layerGroup().addTo(this._map);
      }

      this._mapLayerGroup.clearLayers();
      const bounds = [];

      if (track.length >= 2) {
        L.polyline(track, {
          color: "#FF9F43",
          weight: 4,
          opacity: 0.9,
        }).addTo(this._mapLayerGroup);
        for (const pt of track) bounds.push(pt);
      } else if (track.length === 1) {
        bounds.push(track[0]);
      }

      if (hasStart) {
        const startPt = [trip.start_lat, trip.start_lon];
        bounds.push(startPt);
        L.circleMarker(startPt, {
          radius: 7,
          color: "#FF9F43",
          fillColor: "#0B0F14",
          fillOpacity: 1,
          weight: 3,
        })
          .bindPopup(`<strong>${escapeHtml(t.startMarker)}</strong>`)
          .addTo(this._mapLayerGroup);
      }

      const currency = this._currency();
      for (const stop of stops) {
        const pt = [Number(stop.latitude), Number(stop.longitude)];
        bounds.push(pt);
        const kindKey = String(stop.kind || "").toLowerCase();
        const color = KIND_COLORS[kindKey] || "#FF9F43";
        const popupLines = [];
        const heading = stop.name || stop.kind || t.stops;
        popupLines.push(`<strong>${escapeHtml(heading)}</strong>`);
        if (stop.note) popupLines.push(escapeHtml(stop.note));
        if (stop.tip) popupLines.push(escapeHtml(formatMoney(stop.tip, currency)));
        L.circleMarker(pt, {
          radius: 7,
          color: "#ffffff",
          fillColor: color,
          fillOpacity: 0.95,
          weight: 2,
        })
          .bindPopup(popupLines.join("<br>"))
          .addTo(this._mapLayerGroup);
      }

      if (bounds.length === 1) {
        this._map.setView(bounds[0], 15);
      } else if (bounds.length > 1) {
        this._map.fitBounds(bounds, { padding: [24, 24], maxZoom: 16 });
      }
      this._mapSignature = sig;
      window.setTimeout(() => this._map?.invalidateSize(), 120);
    } catch (err) {
      this._error = err?.message || String(err);
    }
  }
}

if (!customElements.get("ma-tournee-card")) {
  customElements.define("ma-tournee-card", MaTourneeCard);
}

window.customCards = window.customCards || [];
if (!window.customCards.some((card) => card.type === "ma-tournee-card")) {
  window.customCards.push({
    type: "ma-tournee-card",
    name: "Ma tournée",
    description: "Live delivery tour controls, route map (local Leaflet), and KPIs.",
    preview: true,
  });
}
