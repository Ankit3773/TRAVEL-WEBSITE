const STEP_ORDER = ['search', 'buses', 'seats', 'payment', 'confirmation'];
const POLL_INTERVAL_MS = 10000;
const APP_CONFIG = window.NARAYAN_TRAVELS_CONFIG || {};
const API_BASE_URL = normalizeBaseUrl(APP_CONFIG.apiBaseUrl || '');
// Bookings open for a rolling window starting today (today + the next N-1 days).
// Mirrors the backend `app.booking.window-days`; defaults to 7.
const BOOKING_WINDOW_DAYS = Math.max(parseInt(APP_CONFIG.bookingWindowDays, 10) || 7, 1);

const elements = {
  routes: document.getElementById('route-list'),
  tourismRoutes: document.getElementById('tourism-route-list'),
  routeCount: document.getElementById('route-count'),
  tourismCount: document.getElementById('tourism-count'),
  scheduleList: document.getElementById('schedule-list'),
  seatSummary: document.getElementById('seat-summary'),
  seatGrid: document.getElementById('seat-grid'),
  searchForm: document.getElementById('search-form'),
  searchStatus: document.getElementById('search-status'),
  authStatus: document.getElementById('auth-status'),
  forgotPanel: document.getElementById('forgot-password-panel'),
  forgotStatus: document.getElementById('forgot-status'),
  bookingForm: document.getElementById('booking-form'),
  bookingStatus: document.getElementById('booking-status'),
  myBookings: document.getElementById('my-bookings'),
  myBookingsSummary: document.getElementById('my-bookings-summary'),
  myBookingsPagination: document.getElementById('my-bookings-pagination'),
  myBookingsStatus: document.getElementById('my-bookings-status'),
  myBookingsRefresh: document.getElementById('my-bookings-refresh'),
  adminPanel: document.getElementById('admin-panel'),
  adminStatus: document.getElementById('admin-status'),
  adminBookings: document.getElementById('admin-bookings'),
  adminBookingsSummary: document.getElementById('admin-bookings-summary'),
  adminBookingsPagination: document.getElementById('admin-bookings-pagination'),
  adminBookingsStatus: document.getElementById('admin-bookings-status'),
  adminBookingsRefresh: document.getElementById('admin-bookings-refresh'),
  adminMetrics: document.getElementById('admin-metrics'),
  adminTrendRange: document.getElementById('admin-trend-range'),
  adminTrendSummary: document.getElementById('admin-trend-summary'),
  adminTrendChart: document.getElementById('admin-trend-chart'),
  adminTrendsRefresh: document.getElementById('admin-trends-refresh'),
  adminMonitoring: document.getElementById('admin-monitoring'),
  adminMonitorRefresh: document.getElementById('admin-monitor-refresh'),
  travelDate: document.getElementById('travel-date'),
  journeyDateText: document.getElementById('journey-date-text'),
  journeyDayHint: document.getElementById('journey-day-hint'),
  todayDateBtn: document.getElementById('date-today-btn'),
  tomorrowDateBtn: document.getElementById('date-tomorrow-btn'),
  dateContent: document.querySelector('.date-content'),
  stepper: document.getElementById('stepper'),
  flowStatus: document.getElementById('flow-status'),
  busListCopy: document.getElementById('bus-list-copy'),
  journeySummary: document.getElementById('journey-summary'),
  paymentSummary: document.getElementById('payment-summary'),
  paymentActionTitle: document.getElementById('payment-action-title'),
  paymentActionCopy: document.getElementById('payment-action-copy'),
  paymentActionBtn: document.getElementById('payment-action-btn'),
  paymentStatus: document.getElementById('payment-status'),
  confirmationCard: document.getElementById('confirmation-card'),
  views: {
    search: document.getElementById('view-search'),
    buses: document.getElementById('view-buses'),
    seats: document.getElementById('view-seats'),
    payment: document.getElementById('view-payment'),
    confirmation: document.getElementById('view-confirmation')
  }
};

const state = {
  currentStep: 'search',
  routeList: [],
  tourismRouteList: [],
  schedules: [],
  selectedSchedule: null,
  selectedSeat: null,
  seatData: null,
  pendingTraveller: null,
  paymentDraft: null,
  confirmation: null,
  seatPoller: null,
  myBookingsPage: {
    status: '',
    page: 0,
    size: 5
  },
  adminBookingsPage: {
    status: '',
    page: 0,
    size: 6
  },
  adminTrendRangeDays: 7
};

function escapeHtml(str) {
  if (str == null) return '';
  return String(str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}
const e = escapeHtml;

function normalizeBaseUrl(value) {
  if (!value) return '';
  return value.endsWith('/') ? value.slice(0, -1) : value;
}

function resolveApiUrl(path) {
  if (!path) return path;
  if (/^https?:\/\//i.test(path)) return path;
  if (!path.startsWith('/')) return path;
  return `${API_BASE_URL}${path}`;
}

function toIsoDate(date) {
  const year = date.getFullYear();
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return `${year}-${month}-${day}`;
}

function parseIsoDate(isoDate) {
  const [year, month, day] = isoDate.split('-').map(Number);
  return new Date(year, month - 1, day);
}

function formatJourneyDate(isoDate) {
  if (!isoDate) return '--';
  const date = parseIsoDate(isoDate);
  const text = date.toLocaleDateString('en-GB', { day: '2-digit', month: 'short', year: 'numeric' });
  const [day, month, year] = text.split(' ');
  return `${day} ${month}, ${year}`;
}

function formatDisplayDate(isoDate) {
  if (!isoDate) return '-';
  return parseIsoDate(isoDate).toLocaleDateString('en-IN', {
    day: 'numeric',
    month: 'short',
    year: 'numeric'
  });
}

function formatTime(timeValue) {
  if (!timeValue) return '-';
  return timeValue.slice(0, 5);
}

function formatAmount(amount) {
  if (amount == null) return '-';
  return `Rs ${Number(amount).toFixed(0)}`;
}

function formatDateTime(dateTimeValue) {
  if (!dateTimeValue) return '-';
  const date = new Date(dateTimeValue);
  if (Number.isNaN(date.getTime())) return '-';
  return date.toLocaleString('en-IN', {
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit'
  });
}

function journeyHint(isoDate) {
  if (!isoDate) return '(Select date)';
  const selected = parseIsoDate(isoDate);
  const today = new Date();
  today.setHours(0, 0, 0, 0);
  const tomorrow = new Date(today);
  tomorrow.setDate(tomorrow.getDate() + 1);
  selected.setHours(0, 0, 0, 0);

  if (selected.getTime() === today.getTime()) return '(Today)';
  if (selected.getTime() === tomorrow.getTime()) return '(Tomorrow)';
  return `(${selected.toLocaleDateString('en-US', { weekday: 'long' })})`;
}

function refreshJourneyDateUI() {
  const today = toIsoDate(new Date());
  const tomorrow = toIsoDate(new Date(Date.now() + 24 * 60 * 60 * 1000));
  // Last bookable date: today + (window - 1) days, so the picker only opens the window.
  const maxDate = toIsoDate(new Date(Date.now() + (BOOKING_WINDOW_DAYS - 1) * 24 * 60 * 60 * 1000));

  // Keep the picker inside the booking window: no past dates, nothing past the horizon.
  elements.travelDate.min = today;
  elements.travelDate.max = maxDate;

  // If the input somehow holds a past date (stale value, manual entry), snap to today;
  // if it's beyond the window, snap back to the last bookable date.
  if (elements.travelDate.value && elements.travelDate.value < today) {
    elements.travelDate.value = today;
  } else if (elements.travelDate.value && elements.travelDate.value > maxDate) {
    elements.travelDate.value = maxDate;
  }

  const selectedDate = elements.travelDate.value;
  elements.journeyDateText.textContent = formatJourneyDate(selectedDate);
  elements.journeyDayHint.textContent = journeyHint(selectedDate);
  elements.todayDateBtn.classList.toggle('active', selectedDate === today);
  elements.tomorrowDateBtn.classList.toggle('active', selectedDate === tomorrow);
}

function setJourneyDate(offsetDays) {
  const date = new Date();
  date.setHours(0, 0, 0, 0);
  date.setDate(date.getDate() + offsetDays);
  elements.travelDate.value = toIsoDate(date);
  refreshJourneyDateUI();
}

function currentUser() {
  const raw = localStorage.getItem('authUser');
  if (!raw) return null;
  try {
    return JSON.parse(raw);
  } catch {
    return null;
  }
}

function isAdmin() {
  return currentUser()?.role === 'ADMIN';
}

function getToken() {
  return localStorage.getItem('authToken');
}

function setAuth(data) {
  localStorage.setItem('authToken', data.token);
  localStorage.setItem('authUser', JSON.stringify(data));
  updateAuthStatus();
}

function clearAuth() {
  localStorage.removeItem('authToken');
  localStorage.removeItem('authUser');
  updateAuthStatus();
}

function showForgotStatus(message, isError = false) {
  elements.forgotStatus.textContent = message;
  elements.forgotStatus.className = `summary ${isError ? 'status-err' : 'status-ok'}`;
}

function normalizeBookingStatus(status) {
  return status === 'CONFIRMED' ? 'BOOKED' : status;
}

function formatSeatNumbers(booking) {
  if (Array.isArray(booking.seatNumbers) && booking.seatNumbers.length > 0) {
    return booking.seatNumbers.join(', ');
  }
  return booking.seatNumber ?? '-';
}

function formatPaymentStatus(booking) {
  return booking.paymentStatus || 'PENDING';
}

function statusFilterLabel(status) {
  return status ? normalizeBookingStatus(status) : 'ALL';
}

async function api(url, options = {}) {
  const headers = { ...(options.headers || {}) };
  if (options.body) headers['Content-Type'] = 'application/json';
  if (options.auth && getToken()) headers.Authorization = `Bearer ${getToken()}`;

  const res = await fetch(resolveApiUrl(url), { ...options, headers });
  const isJson = res.headers.get('content-type')?.includes('application/json');
  const body = isJson ? await res.json() : null;
  if (!res.ok) throw new Error(body?.error || 'Request failed');
  return body;
}

function setFlowStep(step, statusMessage) {
  state.currentStep = step;
  const currentIndex = STEP_ORDER.indexOf(step);

  STEP_ORDER.forEach((stepName, index) => {
    const view = elements.views[stepName];
    if (view) {
      view.classList.toggle('hidden', stepName !== step);
      view.classList.toggle('active', stepName === step);
    }

    const stepItem = elements.stepper.querySelector(`[data-step="${stepName}"]`);
    if (!stepItem) return;
    stepItem.classList.remove('active', 'complete');
    if (index < currentIndex) stepItem.classList.add('complete');
    if (index === currentIndex) stepItem.classList.add('active');
  });

  elements.flowStatus.textContent = statusMessage || flowMessageForStep(step);
  if (step !== 'seats') {
    stopSeatPolling();
  }
  updateJourneySummary();
}

function flowMessageForStep(step) {
  switch (step) {
    case 'search':
      return 'Start by searching a route.';
    case 'buses':
      return 'Review matching schedules and choose one bus.';
    case 'seats':
      return 'Select a free seat while availability keeps refreshing.';
    case 'payment':
      return 'Review the trip and finish the payment step.';
    case 'confirmation':
      return 'Booking confirmed. The final summary is ready.';
    default:
      return 'Continue the booking flow.';
  }
}

function scheduleRouteLabel(schedule) {
  if (!schedule) return 'Not selected';
  return `${schedule.route.source} -> ${schedule.route.destination}`;
}

function selectedPaymentLabel() {
  if (state.confirmation) {
    return `${state.confirmation.paymentMode} / ${state.confirmation.paymentStatus}`;
  }
  if (state.pendingTraveller) {
    return state.pendingTraveller.paymentMode;
  }
  return 'Not selected';
}

function updateJourneySummary() {
  const schedule = state.selectedSchedule;
  const date = state.confirmation?.travelDate || schedule?.travelDate;
  const busLabel = state.confirmation ? `#${state.confirmation.bookingId}` : schedule?.bus?.busNumber;
  const seatLabel = state.confirmation
    ? formatSeatNumbers(state.confirmation)
    : state.selectedSeat ?? 'Not selected';

  elements.journeySummary.innerHTML = `
    <div><span>Route</span><strong>${scheduleRouteLabel(schedule)}</strong></div>
    <div><span>Date</span><strong>${formatDisplayDate(date)}</strong></div>
    <div><span>Bus</span><strong>${busLabel || 'Not selected'}</strong></div>
    <div><span>Seat</span><strong>${seatLabel}</strong></div>
    <div><span>Payment</span><strong>${selectedPaymentLabel()}</strong></div>
  `;
}

function renderRoutes(routes) {
  state.routeList = routes;
  elements.routeCount.textContent = String(routes.length);
  if (!routes.length) {
    elements.routes.innerHTML = '<div class="item muted">No routes found.</div>';
    return;
  }

  elements.routes.innerHTML = routes
    .map(route => `
      <div class="item">
        <div class="row"><strong>${e(route.source)} -> ${e(route.destination)}</strong><span>${e(route.distanceKm)} km</span></div>
        <div class="row muted"><span>${route.tourismRoute ? 'Tourism route' : 'Regular route'}</span><span>${route.active ? 'Active' : 'Inactive'}</span></div>
      </div>
    `)
    .join('');
}

function renderTourismRoutes(routes) {
  state.tourismRouteList = routes;
  elements.tourismCount.textContent = String(routes.length);
  if (!routes.length) {
    elements.tourismRoutes.innerHTML = '<div class="item muted">No tourism routes available right now.</div>';
    return;
  }

  elements.tourismRoutes.innerHTML = routes
    .map(route => `
      <div class="item">
        <div class="row"><strong>${e(route.source)} -> ${e(route.destination)}</strong><span>${e(route.distanceKm)} km</span></div>
        <div class="row muted"><span>Tourism Route</span><span>AC Fleet Circuit</span></div>
      </div>
    `)
    .join('');
}

function renderSchedules(schedules) {
  state.schedules = schedules;
  if (!schedules.length) {
    elements.scheduleList.innerHTML = '<div class="item muted">No schedules for selected search.</div>';
    return;
  }

  elements.scheduleList.innerHTML = schedules
    .map(schedule => `
      <article class="bus-card">
        <div class="bus-card-top">
          <div>
            <p class="section-tag">${e(schedule.route.source)} to ${e(schedule.route.destination)}</p>
            <h4>${e(schedule.bus.busNumber)}</h4>
          </div>
          <strong>${formatAmount(schedule.baseFare)}</strong>
        </div>
        <div class="bus-line">
          <span class="bus-chip">${e(schedule.bus.busType)}</span>
          <span class="bus-chip">${formatDisplayDate(schedule.travelDate)}</span>
          <span class="bus-chip">${formatTime(schedule.departureTime)} - ${formatTime(schedule.arrivalTime)}</span>
          <span class="bus-chip">${schedule.route.distanceKm} km</span>
        </div>
        <div class="summary-row summary-row-bus">
          <span class="hint">Schedule #${schedule.id}</span>
          <button type="button" data-schedule-id="${schedule.id}">Choose Seats</button>
        </div>
      </article>
    `)
    .join('');

  elements.scheduleList.querySelectorAll('[data-schedule-id]').forEach(button => {
    button.addEventListener('click', () => {
      const scheduleId = Number(button.dataset.scheduleId);
      const selected = state.schedules.find(schedule => schedule.id === scheduleId);
      if (!selected) return;
      state.selectedSchedule = selected;
      state.selectedSeat = null;
      state.pendingTraveller = null;
      state.paymentDraft = null;
      state.confirmation = null;
      loadSeats(scheduleId, true);
    });
  });
}

function renderSeats(data) {
  state.seatData = data;
  const lockedSeats = data.lockedSeats || [];
  const booked = new Set(data.bookedSeats || []);
  const locked = new Set(lockedSeats);
  const available = new Set(data.availableSeats || []);

  if (state.selectedSeat && !available.has(state.selectedSeat)) {
    state.selectedSeat = null;
    elements.bookingForm.classList.add('hidden');
    elements.bookingStatus.textContent = 'The previously selected seat is no longer available. Choose another seat.';
    elements.bookingStatus.className = 'summary status-err';
  }

  elements.seatSummary.textContent =
    `Schedule ${data.tripScheduleId}: ${data.bookedSeats.length} booked, ${lockedSeats.length} locked, ${data.availableSeats.length} available out of ${data.totalSeats}. Auto-refresh every ${POLL_INTERVAL_MS / 1000}s.`;

  elements.seatGrid.innerHTML = Array.from({ length: data.totalSeats }, (_, index) => index + 1)
    .map(num => {
      const isBooked = booked.has(num);
      const isLocked = locked.has(num);
      const cls = isBooked
        ? 'seat booked'
        : isLocked
          ? 'seat locked'
          : `seat available${state.selectedSeat === num ? ' selected' : ''}`;
      return `<div class="${cls}" data-seat="${num}">${num}</div>`;
    })
    .join('');

  elements.seatGrid.querySelectorAll('.seat.available').forEach(seatEl => {
    seatEl.addEventListener('click', () => {
      if (!getToken()) {
        elements.bookingStatus.textContent = 'Login first to continue to the seat selection step.';
        elements.bookingStatus.className = 'summary status-err';
        return;
      }
      state.selectedSeat = Number(seatEl.dataset.seat);
      document.getElementById('book-seat').value = state.selectedSeat;
      elements.bookingForm.classList.remove('hidden');
      elements.bookingStatus.textContent = `Seat ${state.selectedSeat} selected. Fill traveller details to continue.`;
      elements.bookingStatus.className = 'summary status-ok';
      renderSeats(state.seatData);
      updateJourneySummary();
    });
  });
}

function startSeatPolling() {
  stopSeatPolling();
  if (!state.selectedSchedule) return;
  state.seatPoller = window.setInterval(() => {
    if (state.currentStep !== 'seats' || !state.selectedSchedule) return;
    loadSeats(state.selectedSchedule.id, false, true);
  }, POLL_INTERVAL_MS);
}

function stopSeatPolling() {
  if (state.seatPoller) {
    window.clearInterval(state.seatPoller);
    state.seatPoller = null;
  }
}

async function loadRoutes() {
  try {
    const routes = await api('/api/routes');
    renderRoutes(routes);
    populateRouteOptions(routes);
  } catch {
    elements.routes.innerHTML = '<div class="item muted">Failed to load routes.</div>';
  }
}

// Fill the From/To autocomplete lists with the real cities we actually run,
// so people pick a valid route instead of guessing and getting an empty search.
function populateRouteOptions(routes) {
  if (!Array.isArray(routes)) return;
  const fill = (listId, values) => {
    const list = document.getElementById(listId);
    if (!list) return;
    list.innerHTML = Array.from(new Set(values.filter(Boolean)))
      .sort()
      .map(city => `<option value="${e(city)}"></option>`)
      .join('');
  };
  fill('source-options', routes.map(r => r.source));
  fill('destination-options', routes.map(r => r.destination));
}

async function loadTourismRoutes() {
  try {
    renderTourismRoutes(await api('/api/routes/tourism'));
  } catch {
    elements.tourismRoutes.innerHTML = '<div class="item muted">Failed to load tourism routes.</div>';
  }
}

async function loadSchedules(params = '') {
  try {
    const schedules = await api(`/api/schedules${params}`);
    renderSchedules(schedules);
    return schedules;
  } catch {
    elements.scheduleList.innerHTML = '<div class="item muted">Failed to load schedules.</div>';
    return null;
  }
}

async function loadSeats(scheduleId, activateStep = true, silent = false) {
  state.selectedSchedule = state.selectedSchedule || state.schedules.find(schedule => schedule.id === Number(scheduleId)) || null;
  if (!silent) {
    state.selectedSeat = null;
    state.pendingTraveller = null;
    state.paymentDraft = null;
    state.confirmation = null;
    elements.bookingForm.classList.add('hidden');
    elements.paymentStatus.textContent = '';
    elements.bookingStatus.textContent = '';
  }

  try {
    const data = await api(`/api/schedules/${scheduleId}/seats`);
    renderSeats(data);
    if (activateStep) {
      setFlowStep('seats', `Seat Selection Page ready for ${scheduleRouteLabel(state.selectedSchedule)}.`);
    }
    if (activateStep || state.currentStep === 'seats') {
      startSeatPolling();
    }
  } catch {
    elements.seatSummary.textContent = 'Failed to load seat availability.';
    elements.seatGrid.innerHTML = '';
  }
}

function renderPaymentSummary() {
  const schedule = state.selectedSchedule;
  const pending = state.pendingTraveller;
  if (!schedule || !pending) {
    elements.paymentSummary.innerHTML = '<div><span>Status</span><strong>No pending booking</strong></div>';
    return;
  }

  elements.paymentSummary.innerHTML = `
    <div><span>Route</span><strong>${e(schedule.route.source)} -> ${e(schedule.route.destination)}</strong></div>
    <div><span>Date</span><strong>${formatDisplayDate(schedule.travelDate)}</strong></div>
    <div><span>Bus</span><strong>${e(schedule.bus.busNumber)} (${e(schedule.bus.busType)})</strong></div>
    <div><span>Time</span><strong>${formatTime(schedule.departureTime)} - ${formatTime(schedule.arrivalTime)}</strong></div>
    <div><span>Seat</span><strong>${e(state.selectedSeat)}</strong></div>
    <div><span>Passenger</span><strong>${e(pending.passengerName)}</strong></div>
    <div><span>Phone</span><strong>${e(pending.passengerPhone)}</strong></div>
    <div><span>Fare</span><strong>${formatAmount(schedule.baseFare)}</strong></div>
    <div><span>Payment Mode</span><strong>${e(pending.paymentMode)}</strong></div>
  `;
}

function refreshPaymentAction() {
  const pending = state.pendingTraveller;
  if (!pending) {
    elements.paymentActionTitle.textContent = 'Payment Action';
    elements.paymentActionCopy.textContent = 'Create a payment session or confirm pay-on-board.';
    elements.paymentActionBtn.textContent = 'Continue';
    elements.paymentActionBtn.disabled = true;
    return;
  }

  elements.paymentActionBtn.disabled = false;

  if (pending.paymentMode === 'ONLINE' && !state.paymentDraft) {
    elements.paymentActionTitle.textContent = 'Create Mock Checkout';
    elements.paymentActionCopy.textContent = 'A seat lock and mock payment session will be created first.';
    elements.paymentActionBtn.textContent = 'Start payment';
    return;
  }

  if (pending.paymentMode === 'ONLINE' && state.paymentDraft) {
    elements.paymentActionTitle.textContent = 'Complete Mock Payment';
    elements.paymentActionCopy.textContent = `Session ${state.paymentDraft.paymentSessionId} is ready. Verify it to finalize the booking.`;
    elements.paymentActionBtn.textContent = 'Complete payment';
    return;
  }

  elements.paymentActionTitle.textContent = 'Confirm Pay On Board';
  elements.paymentActionCopy.textContent = 'This final step creates the booking with payment status PENDING.';
  elements.paymentActionBtn.textContent = 'Confirm booking';
}

function renderConfirmation(booking) {
  elements.confirmationCard.innerHTML = `
    <div class="confirmation-row"><span>Booking ID</span><strong>#${e(booking.bookingId)}</strong></div>
    <div class="confirmation-row"><span>Route</span><strong>${e(booking.source)} -> ${e(booking.destination)}</strong></div>
    <div class="confirmation-row"><span>Travel</span><strong>${formatDisplayDate(booking.travelDate)} | ${formatTime(booking.departureTime)}</strong></div>
    <div class="confirmation-row"><span>Seats</span><strong>${e(formatSeatNumbers(booking))}</strong></div>
    <div class="confirmation-row"><span>Passenger</span><strong>${e(booking.passengerName)}</strong></div>
    <div class="confirmation-row"><span>Booking Status</span><strong>${e(normalizeBookingStatus(booking.bookingStatus))}</strong></div>
    <div class="confirmation-row"><span>Payment</span><strong>${e(booking.paymentMode)} / ${e(formatPaymentStatus(booking))}</strong></div>
    <div class="confirmation-row"><span>Amount</span><strong>${formatAmount(booking.amount)}</strong></div>
    <div class="confirmation-row"><span>Reference</span><strong>${e(booking.paymentReference || booking.paymentSessionId || 'Not required')}</strong></div>
  `;
}

function renderPagination(container, pageData, onPageChange) {
  if (!container || !pageData || pageData.totalPages <= 1) {
    if (container) {
      container.innerHTML = '';
      container.classList.add('hidden');
    }
    return;
  }

  const current = pageData.page || 0;
  const totalPages = pageData.totalPages || 0;
  const start = Math.max(0, current - 1);
  const end = Math.min(totalPages - 1, current + 1);
  const pageButtons = [];

  for (let page = start; page <= end; page += 1) {
    pageButtons.push(`
      <button type="button" class="page-btn${page === current ? ' active' : ''}" data-page="${page}">
        ${page + 1}
      </button>
    `);
  }

  container.innerHTML = `
    <div class="pagination-copy">Page ${current + 1} of ${totalPages}</div>
    <div class="pagination-actions">
      <button type="button" class="page-btn" data-page="${current - 1}" ${pageData.first ? 'disabled' : ''}>Prev</button>
      ${pageButtons.join('')}
      <button type="button" class="page-btn" data-page="${current + 1}" ${pageData.last ? 'disabled' : ''}>Next</button>
    </div>
  `;
  container.classList.remove('hidden');
  container.querySelectorAll('[data-page]').forEach(button => {
    button.addEventListener('click', () => {
      const nextPage = Number(button.dataset.page);
      if (Number.isNaN(nextPage) || nextPage < 0 || nextPage >= totalPages || nextPage === current) return;
      onPageChange(nextPage);
    });
  });
}

function renderMyBookings(pageData) {
  const items = pageData?.items || [];
  const statusLabel = statusFilterLabel(state.myBookingsPage.status);
  const startIndex = items.length ? state.myBookingsPage.page * state.myBookingsPage.size + 1 : 0;
  const endIndex = items.length ? startIndex + items.length - 1 : 0;

  if (!items.length) {
    elements.myBookingsSummary.textContent = `No bookings found for ${statusLabel}.`;
    elements.myBookings.innerHTML = '<div class="item muted">No booking history available for the selected filter.</div>';
    renderPagination(elements.myBookingsPagination, null, () => {});
    return;
  }

  elements.myBookingsSummary.textContent =
    `Showing ${startIndex}-${endIndex} of ${pageData.totalElements} booking(s) | Filter: ${statusLabel}`;

  elements.myBookings.innerHTML = items.map(booking => `
    <div class="item">
      <div class="row">
        <strong>${e(booking.source)} -> ${e(booking.destination)}</strong>
        <span class="info-pill">${e(normalizeBookingStatus(booking.bookingStatus))} | ${e(formatPaymentStatus(booking))}</span>
      </div>
      <div class="row muted">
        <span>${e(booking.busNumber)} | Seat(s) ${e(formatSeatNumbers(booking))} | ${formatDisplayDate(booking.travelDate)} ${formatTime(booking.departureTime)}</span>
        <span>${formatAmount(booking.amount)}</span>
      </div>
      <div class="row muted">
        <span>Booked ${formatDateTime(booking.bookedAt)}</span>
        <span>${e(booking.paymentMode)}${booking.paymentReference ? ` | Ref ${e(booking.paymentReference)}` : ''}</span>
      </div>
      <div class="row">
        <span class="muted">Booking #${e(booking.bookingId)}${booking.cancelledAt ? ` | Cancelled ${formatDateTime(booking.cancelledAt)}` : ''}</span>
        ${normalizeBookingStatus(booking.bookingStatus) === 'BOOKED'
          ? `<button type="button" data-cancel="${e(booking.bookingId)}">Cancel</button>`
          : '<span class="muted">Cancelled</span>'}
      </div>
    </div>
  `).join('');

  renderPagination(elements.myBookingsPagination, pageData, nextPage => {
    state.myBookingsPage.page = nextPage;
    loadMyBookings();
  });

  elements.myBookings.querySelectorAll('[data-cancel]').forEach(button => {
    button.addEventListener('click', async () => {
      const bookingId = Number(button.dataset.cancel);
      if (!window.confirm(`Cancel booking #${bookingId}? The seat will be released.`)) return;

      try {
        await api(`/api/bookings/${bookingId}`, { method: 'DELETE', auth: true });
        await loadMyBookings();
        if (isAdmin()) {
          await loadAdminDashboard();
        }
        if (state.selectedSchedule) await loadSeats(state.selectedSchedule.id, false, true);
      } catch (err) {
        alert(err.message);
      }
    });
  });
}

async function loadMyBookings(options = {}) {
  if (!getToken()) {
    state.myBookingsPage.page = 0;
    elements.myBookingsSummary.textContent = 'Login to see your bookings.';
    elements.myBookings.innerHTML = '<div class="item muted">Login to see your bookings.</div>';
    renderPagination(elements.myBookingsPagination, null, () => {});
    return;
  }

  if (options.resetPage) {
    state.myBookingsPage.page = 0;
  }

  state.myBookingsPage.status = elements.myBookingsStatus?.value || '';
  const params = new URLSearchParams({
    page: String(state.myBookingsPage.page),
    size: String(state.myBookingsPage.size)
  });
  if (state.myBookingsPage.status) {
    params.set('status', state.myBookingsPage.status);
  }

  try {
    const pageData = await api(`/api/my-bookings/paged?${params.toString()}`, { auth: true });
    if (pageData.totalPages > 0 && !pageData.items.length && state.myBookingsPage.page >= pageData.totalPages) {
      state.myBookingsPage.page = pageData.totalPages - 1;
      return loadMyBookings();
    }
    renderMyBookings(pageData);
  } catch (err) {
    elements.myBookingsSummary.textContent = 'Could not fetch booking history.';
    elements.myBookings.innerHTML = `<div class="item muted">${err.message}</div>`;
    renderPagination(elements.myBookingsPagination, null, () => {});
  }
}

function renderAdminBookings(pageData) {
  const items = pageData?.items || [];
  const statusLabel = statusFilterLabel(state.adminBookingsPage.status);
  const startIndex = items.length ? state.adminBookingsPage.page * state.adminBookingsPage.size + 1 : 0;
  const endIndex = items.length ? startIndex + items.length - 1 : 0;

  if (!items.length) {
    elements.adminBookingsSummary.textContent = `No admin bookings found for ${statusLabel}.`;
    elements.adminBookings.innerHTML = '<div class="item muted">No bookings matched the current admin filter.</div>';
    renderPagination(elements.adminBookingsPagination, null, () => {});
    return;
  }

  elements.adminBookingsSummary.textContent =
    `Showing ${startIndex}-${endIndex} of ${pageData.totalElements} booking(s) | Filter: ${statusLabel}`;

  elements.adminBookings.innerHTML = items.map(booking => `
    <div class="item">
      <div class="row">
        <strong>${e(booking.source)} -> ${e(booking.destination)}</strong>
        <span class="info-pill">${e(normalizeBookingStatus(booking.bookingStatus))} | ${e(formatPaymentStatus(booking))}</span>
      </div>
      <div class="row muted">
        <span>#${e(booking.bookingId)} | ${e(booking.busNumber)} | Seat(s) ${e(formatSeatNumbers(booking))}</span>
        <span>${e(booking.bookedByEmail || 'Unknown customer')}</span>
      </div>
      <div class="row muted">
        <span>${formatDisplayDate(booking.travelDate)} ${formatTime(booking.departureTime)} | Booked ${formatDateTime(booking.bookedAt)}</span>
        <span>${formatAmount(booking.amount)}</span>
      </div>
      <div class="row muted">
        <span>${e(booking.paymentMode)} / ${e(formatPaymentStatus(booking))}${booking.paymentGateway ? ` / ${e(booking.paymentGateway)}` : ''}</span>
        <span>${booking.cancelledAt ? `Cancelled by ${e(booking.cancelledByEmail || booking.cancelledByName || 'system')}` : 'Active booking record'}</span>
      </div>
    </div>
  `).join('');

  renderPagination(elements.adminBookingsPagination, pageData, nextPage => {
    state.adminBookingsPage.page = nextPage;
    loadAdminBookings();
  });
}

async function loadAdminBookings(options = {}) {
  if (!isAdmin()) return;

  if (options.resetPage) {
    state.adminBookingsPage.page = 0;
  }

  state.adminBookingsPage.status = elements.adminBookingsStatus?.value || '';
  const params = new URLSearchParams({
    page: String(state.adminBookingsPage.page),
    size: String(state.adminBookingsPage.size)
  });
  if (state.adminBookingsPage.status) {
    params.set('status', state.adminBookingsPage.status);
  }

  try {
    const pageData = await api(`/api/admin/bookings/paged?${params.toString()}`, { auth: true });
    if (pageData.totalPages > 0 && !pageData.items.length && state.adminBookingsPage.page >= pageData.totalPages) {
      state.adminBookingsPage.page = pageData.totalPages - 1;
      return loadAdminBookings();
    }
    renderAdminBookings(pageData);
  } catch (err) {
    elements.adminBookingsSummary.textContent = 'Could not fetch admin bookings.';
    elements.adminBookings.innerHTML = `<div class="item muted">${err.message}</div>`;
    renderPagination(elements.adminBookingsPagination, null, () => {});
  }
}

function renderAdminMetrics(metrics) {
  elements.adminMetrics.innerHTML = `
    <div class="metric"><div class="label">Total Bookings</div><div class="value">${metrics.totalBookings}</div></div>
    <div class="metric"><div class="label">Booked</div><div class="value">${metrics.confirmedBookings}</div></div>
    <div class="metric"><div class="label">Cancelled</div><div class="value">${metrics.cancelledBookings}</div></div>
    <div class="metric"><div class="label">Active Routes</div><div class="value">${metrics.activeRoutes}</div></div>
    <div class="metric"><div class="label">Active Buses</div><div class="value">${metrics.activeBuses}</div></div>
    <div class="metric"><div class="label">Active Schedules</div><div class="value">${metrics.activeSchedules}</div></div>
    <div class="metric"><div class="label">Upcoming Schedules</div><div class="value">${metrics.upcomingSchedules}</div></div>
    <div class="metric"><div class="label">Seat Capacity</div><div class="value">${metrics.totalSeatCapacity}</div></div>
    <div class="metric"><div class="label">Occupancy %</div><div class="value">${metrics.occupancyPercent}</div></div>
  `;
}

async function loadAdminMetrics() {
  if (!isAdmin()) return;
  try {
    const metrics = await api('/api/admin/metrics', { auth: true });
    renderAdminMetrics(metrics);
  } catch (err) {
    elements.adminMetrics.innerHTML = `<div class="item muted">${err.message}</div>`;
  }
}

function renderAdminTrends(trend) {
  const items = trend?.items || [];
  if (!items.length) {
    elements.adminTrendSummary.innerHTML = '<div class="item muted">No booking trend data is available for the selected date range.</div>';
    elements.adminTrendChart.innerHTML = '';
    return;
  }

  const maxVolume = Math.max(...items.map(point => point.confirmedBookings + point.cancelledBookings), 1);
  elements.adminTrendSummary.innerHTML = `
    <div class="metric panel-metric">
      <div class="label">Window</div>
      <div class="value">${trend.fromDate} to ${trend.toDate}</div>
    </div>
    <div class="metric panel-metric">
      <div class="label">Booked</div>
      <div class="value">${trend.totalConfirmedBookings}</div>
    </div>
    <div class="metric panel-metric">
      <div class="label">Cancelled</div>
      <div class="value">${trend.totalCancelledBookings}</div>
    </div>
    <div class="metric panel-metric">
      <div class="label">Revenue</div>
      <div class="value">${formatAmount(trend.totalConfirmedRevenue)}</div>
    </div>
  `;

  elements.adminTrendChart.innerHTML = items.map(point => {
    const confirmedWidth = ((point.confirmedBookings / maxVolume) * 100).toFixed(1);
    const cancelledWidth = ((point.cancelledBookings / maxVolume) * 100).toFixed(1);

    return `
      <div class="trend-row">
        <div class="trend-date">${formatDisplayDate(point.date)}</div>
        <div class="trend-bar-track">
          <span class="trend-bar confirmed" style="width:${confirmedWidth}%"></span>
          <span class="trend-bar cancelled" style="width:${cancelledWidth}%"></span>
        </div>
        <div class="trend-values">
          <span>B ${point.confirmedBookings}</span>
          <span>C ${point.cancelledBookings}</span>
          <strong>${formatAmount(point.confirmedRevenue)}</strong>
        </div>
      </div>
    `;
  }).join('');
}

async function loadAdminTrends() {
  if (!isAdmin()) return;

  state.adminTrendRangeDays = Number(elements.adminTrendRange?.value || state.adminTrendRangeDays || 7);
  const toDate = new Date();
  toDate.setHours(0, 0, 0, 0);
  const fromDate = new Date(toDate);
  fromDate.setDate(fromDate.getDate() - (state.adminTrendRangeDays - 1));

  const params = new URLSearchParams({
    fromDate: toIsoDate(fromDate),
    toDate: toIsoDate(toDate)
  });

  try {
    const trend = await api(`/api/admin/metrics/trends?${params.toString()}`, { auth: true });
    renderAdminTrends(trend);
  } catch (err) {
    elements.adminTrendSummary.innerHTML = `<div class="item muted">${err.message}</div>`;
    elements.adminTrendChart.innerHTML = '';
  }
}

function renderAdminMonitoring(monitoring) {
  const appInfo = monitoring.info?.app || {};
  const javaInfo = monitoring.info?.java || {};
  const metricsCount = monitoring.metrics?.names?.length || 0;

  elements.adminMonitoring.innerHTML = `
    <div class="monitor-card">
      <div class="label">Health</div>
      <div class="monitor-value">${monitoring.health?.status || 'UNKNOWN'}</div>
      <div class="monitor-copy">Overall actuator health endpoint.</div>
    </div>
    <div class="monitor-card">
      <div class="label">Readiness</div>
      <div class="monitor-value">${monitoring.readiness?.status || 'UNKNOWN'}</div>
      <div class="monitor-copy">Traffic acceptance probe for deploy/load balancer checks.</div>
    </div>
    <div class="monitor-card">
      <div class="label">App Stage</div>
      <div class="monitor-value">${appInfo.stage || '-'}</div>
      <div class="monitor-copy">${appInfo.frontend || 'Frontend unknown'}</div>
    </div>
    <div class="monitor-card">
      <div class="label">Metrics</div>
      <div class="monitor-value">${metricsCount}</div>
      <div class="monitor-copy">Actuator metric names currently exposed.</div>
    </div>
    <div class="monitor-card">
      <div class="label">Java</div>
      <div class="monitor-value">${javaInfo.version || '-'}</div>
      <div class="monitor-copy">${javaInfo.vendor || 'JVM vendor unavailable'}</div>
    </div>
    <div class="monitor-card">
      <div class="label">Prometheus</div>
      <div class="monitor-value">Enabled</div>
      <div class="monitor-copy">Scrape endpoint available at /actuator/prometheus.</div>
    </div>
  `;
}

async function loadAdminMonitoring() {
  if (!isAdmin()) return;
  try {
    const [health, readiness, info, metrics] = await Promise.all([
      api('/actuator/health'),
      api('/actuator/health/readiness'),
      api('/actuator/info'),
      api('/actuator/metrics', { auth: true })
    ]);
    renderAdminMonitoring({ health, readiness, info, metrics });
  } catch (err) {
    elements.adminMonitoring.innerHTML = `<div class="item muted">${err.message}</div>`;
  }
}

async function loadAdminDashboard() {
  if (!isAdmin()) return;
  await Promise.all([
    loadAdminMetrics(),
    loadAdminBookings(),
    loadAdminTrends(),
    loadAdminMonitoring()
  ]);
}

function updateAuthStatus() {
  const user = currentUser();
  if (!user) {
    elements.authStatus.textContent = 'Not logged in.';
    elements.bookingForm.classList.add('hidden');
    elements.adminPanel.classList.add('hidden');
    document.getElementById('admin-marriage-panel').classList.add('hidden');
    elements.adminBookingsSummary.textContent = 'Admin login required.';
    elements.adminBookings.innerHTML = '<div class="item muted">Admin login required.</div>';
    elements.adminTrendSummary.innerHTML = '<div class="item muted">Admin login required.</div>';
    elements.adminTrendChart.innerHTML = '';
    elements.adminMonitoring.innerHTML = '<div class="item muted">Admin login required.</div>';
    loadMyBookings();
    return;
  }

  elements.authStatus.textContent = `Logged in as ${user.name} (${user.role})`;
  loadMyBookings();
  if (user.role === 'ADMIN') {
    elements.adminPanel.classList.remove('hidden');
    document.getElementById('admin-marriage-panel').classList.remove('hidden');
    document.getElementById('admin-tourism-panel').classList.remove('hidden');
    loadAdminDashboard();
    loadAdminMarriageInquiries();
    loadAdminTourismInquiries();
  } else {
    document.getElementById('admin-marriage-panel').classList.add('hidden');
    document.getElementById('admin-tourism-panel').classList.add('hidden');
    elements.adminPanel.classList.add('hidden');
    elements.adminBookingsSummary.textContent = 'Admin login required.';
    elements.adminBookings.innerHTML = '<div class="item muted">Admin login required.</div>';
    elements.adminTrendSummary.innerHTML = '<div class="item muted">Admin login required.</div>';
    elements.adminTrendChart.innerHTML = '';
    elements.adminMonitoring.innerHTML = '<div class="item muted">Admin login required.</div>';
  }
}

async function releasePendingLock() {
  if (!state.paymentDraft?.bookingId) return;
  try {
    await api(`/api/bookings/locks/${state.paymentDraft.bookingId}`, { method: 'DELETE', auth: true });
  } catch {
    // Best-effort unlock when leaving the payment step.
  }
}

function resetBookingFlow(options = {}) {
  stopSeatPolling();
  state.selectedSchedule = null;
  state.selectedSeat = null;
  state.seatData = null;
  state.pendingTraveller = null;
  state.paymentDraft = null;
  state.confirmation = null;
  elements.bookingForm.reset();
  elements.bookingForm.classList.add('hidden');
  elements.paymentStatus.textContent = '';
  elements.bookingStatus.textContent = '';
  elements.paymentSummary.innerHTML = '<div><span>Status</span><strong>No pending booking</strong></div>';
  elements.confirmationCard.innerHTML = '';
  if (options.goToSearch !== false) {
    setFlowStep('search', 'Start by searching a route.');
  } else {
    updateJourneySummary();
  }
}

async function handlePaymentAction() {
  const pending = state.pendingTraveller;
  if (!pending || !state.selectedSchedule || !state.selectedSeat) return;

  elements.paymentActionBtn.disabled = true;
  elements.paymentStatus.textContent = 'Processing...';
  elements.paymentStatus.className = 'summary';

  const payload = {
    tripScheduleId: state.selectedSchedule.id,
    seatNumber: state.selectedSeat,
    passengerName: pending.passengerName,
    passengerPhone: pending.passengerPhone,
    paymentMode: pending.paymentMode
  };

  try {
    if (pending.paymentMode === 'ONLINE' && !state.paymentDraft) {
      const lockedBooking = await api('/api/bookings/locks', {
        method: 'POST',
        body: JSON.stringify(payload),
        auth: true
      });
      const checkout = await api(`/api/bookings/locks/${lockedBooking.bookingId}/payments/checkout`, {
        method: 'POST',
        auth: true
      });
      state.paymentDraft = {
        bookingId: lockedBooking.bookingId,
        paymentSessionId: checkout.paymentSessionId,
        amount: checkout.amount,
        paymentGateway: checkout.paymentGateway
      };
      elements.paymentStatus.textContent = `Payment session ${checkout.paymentSessionId} created for ${formatAmount(checkout.amount)}.`;
      elements.paymentStatus.className = 'summary status-ok';
      refreshPaymentAction();
      updateJourneySummary();
      return;
    }

    if (pending.paymentMode === 'ONLINE' && state.paymentDraft) {
      const response = await api(`/api/bookings/locks/${state.paymentDraft.bookingId}/payments/verify`, {
        method: 'POST',
        body: JSON.stringify({
          paymentSessionId: state.paymentDraft.paymentSessionId,
          gatewayPaymentReference: `mock-${Date.now()}`
        }),
        auth: true
      });
      state.confirmation = response;
      state.pendingTraveller = null;
      state.paymentDraft = null;
      renderConfirmation(response);
      setFlowStep('confirmation', 'Online payment completed and booking confirmed.');
    } else {
      const response = await api('/api/bookings', {
        method: 'POST',
        body: JSON.stringify(payload),
        auth: true
      });
      state.confirmation = response;
      state.pendingTraveller = null;
      renderConfirmation(response);
      setFlowStep('confirmation', 'Booking confirmed with payment on board.');
    }

    elements.bookingForm.reset();
    elements.bookingForm.classList.add('hidden');
    await loadMyBookings();
    if (isAdmin()) {
      await loadAdminDashboard();
    }
    if (state.selectedSchedule) {
      await loadSeats(state.selectedSchedule.id, false, true);
    }
  } catch (err) {
    elements.paymentStatus.textContent = err.message;
    elements.paymentStatus.className = 'summary status-err';
  } finally {
    elements.paymentActionBtn.disabled = false;
    refreshPaymentAction();
    updateJourneySummary();
  }
}

document.getElementById('register-form').addEventListener('submit', async event => {
  event.preventDefault();
  try {
    const payload = {
      name: document.getElementById('reg-name').value.trim(),
      email: document.getElementById('reg-email').value.trim(),
      password: document.getElementById('reg-password').value
    };
    const data = await api('/api/auth/register', { method: 'POST', body: JSON.stringify(payload) });
    setAuth(data);
  } catch (err) {
    alert(err.message);
  }
});

document.getElementById('login-form').addEventListener('submit', async event => {
  event.preventDefault();
  try {
    const payload = {
      email: document.getElementById('login-email').value.trim(),
      password: document.getElementById('login-password').value
    };
    const data = await api('/api/auth/login', { method: 'POST', body: JSON.stringify(payload) });
    setAuth(data);
  } catch (err) {
    alert(err.message);
  }
});

document.getElementById('forgot-toggle-btn').addEventListener('click', () => {
  elements.forgotPanel.classList.toggle('hidden');
  const loginEmail = document.getElementById('login-email').value.trim();
  if (loginEmail) document.getElementById('forgot-email').value = loginEmail;
  elements.forgotStatus.textContent = '';
});

document.getElementById('forgot-password-form').addEventListener('submit', async event => {
  event.preventDefault();
  try {
    const payload = { email: document.getElementById('forgot-email').value.trim() };
    const response = await api('/api/auth/forgot-password', { method: 'POST', body: JSON.stringify(payload) });
    if (response.resetToken) {
      document.getElementById('reset-token').value = response.resetToken;
      showForgotStatus('Reset token generated. Use it below to set a new password.');
    } else {
      showForgotStatus(response.message || 'If the email exists, reset instructions have been generated.');
    }
  } catch (err) {
    showForgotStatus(err.message, true);
  }
});

document.getElementById('reset-password-form').addEventListener('submit', async event => {
  event.preventDefault();
  try {
    const payload = {
      token: document.getElementById('reset-token').value.trim(),
      newPassword: document.getElementById('reset-new-password').value
    };
    const response = await api('/api/auth/reset-password', { method: 'POST', body: JSON.stringify(payload) });
    showForgotStatus(response.message || 'Password updated successfully. You can login now.');
    document.getElementById('login-password').value = '';
    document.getElementById('reset-new-password').value = '';
  } catch (err) {
    showForgotStatus(err.message, true);
  }
});

document.getElementById('logout-btn').addEventListener('click', async () => {
  await releasePendingLock();
  resetBookingFlow();
  clearAuth();
});

if (elements.myBookingsStatus) {
  elements.myBookingsStatus.addEventListener('change', () => {
    loadMyBookings({ resetPage: true });
  });
}

if (elements.myBookingsRefresh) {
  elements.myBookingsRefresh.addEventListener('click', () => {
    loadMyBookings();
  });
}

if (elements.adminBookingsStatus) {
  elements.adminBookingsStatus.addEventListener('change', () => {
    loadAdminBookings({ resetPage: true });
  });
}

if (elements.adminBookingsRefresh) {
  elements.adminBookingsRefresh.addEventListener('click', () => {
    loadAdminBookings();
  });
}

if (elements.adminTrendRange) {
  elements.adminTrendRange.addEventListener('change', () => {
    loadAdminTrends();
  });
}

if (elements.adminTrendsRefresh) {
  elements.adminTrendsRefresh.addEventListener('click', () => {
    loadAdminTrends();
  });
}

if (elements.adminMonitorRefresh) {
  elements.adminMonitorRefresh.addEventListener('click', () => {
    loadAdminMonitoring();
  });
}

document.getElementById('admin-route-form').addEventListener('submit', async event => {
  event.preventDefault();
  try {
    const payload = {
      source: document.getElementById('admin-route-source').value.trim(),
      destination: document.getElementById('admin-route-destination').value.trim(),
      distanceKm: Number(document.getElementById('admin-route-distance').value)
    };
    await api('/api/admin/routes', { method: 'POST', body: JSON.stringify(payload), auth: true });
    elements.adminStatus.textContent = 'Route created successfully.';
    elements.adminStatus.className = 'summary status-ok';
    event.target.reset();
    await loadRoutes();
    await loadTourismRoutes();
    await loadAdminMetrics();
  } catch (err) {
    elements.adminStatus.textContent = err.message;
    elements.adminStatus.className = 'summary status-err';
  }
});

document.getElementById('admin-bus-form').addEventListener('submit', async event => {
  event.preventDefault();
  try {
    const payload = {
      busNumber: document.getElementById('admin-bus-number').value.trim(),
      busType: document.getElementById('admin-bus-type').value,
      totalSeats: Number(document.getElementById('admin-bus-seats').value)
    };
    await api('/api/admin/buses', { method: 'POST', body: JSON.stringify(payload), auth: true });
    elements.adminStatus.textContent = 'Bus created successfully.';
    elements.adminStatus.className = 'summary status-ok';
    event.target.reset();
    await loadAdminMetrics();
  } catch (err) {
    elements.adminStatus.textContent = err.message;
    elements.adminStatus.className = 'summary status-err';
  }
});

document.getElementById('admin-schedule-form').addEventListener('submit', async event => {
  event.preventDefault();
  try {
    const payload = {
      routeId: Number(document.getElementById('admin-sch-route-id').value),
      busId: Number(document.getElementById('admin-sch-bus-id').value),
      travelDate: document.getElementById('admin-sch-date').value,
      departureTime: `${document.getElementById('admin-sch-departure').value}:00`,
      arrivalTime: `${document.getElementById('admin-sch-arrival').value}:00`
    };
    await api('/api/admin/schedules', { method: 'POST', body: JSON.stringify(payload), auth: true });
    elements.adminStatus.textContent = 'Schedule created successfully. Fare was calculated from the route distance.';
    elements.adminStatus.className = 'summary status-ok';
    event.target.reset();
    await loadAdminMetrics();
  } catch (err) {
    elements.adminStatus.textContent = err.message;
    elements.adminStatus.className = 'summary status-err';
  }
});

elements.searchForm.addEventListener('submit', async event => {
  event.preventDefault();
  const source = document.getElementById('source').value.trim();
  const destination = document.getElementById('destination').value.trim();
  const date = elements.travelDate.value;
  elements.searchStatus.textContent = 'Searching schedules...';
  elements.searchStatus.className = 'summary';

  const params = new URLSearchParams();
  if (source) params.set('source', source);
  if (destination) params.set('destination', destination);
  if (date) params.set('date', date);

  let schedules = await loadSchedules(params.toString() ? `?${params.toString()}` : '');
  if (schedules === null) {
    elements.searchStatus.textContent = 'Could not search schedules. Please try again.';
    elements.searchStatus.className = 'summary status-err';
    return;
  }

  let statusText = `${schedules.length} schedule(s) found.`;
  let statusClass = 'summary status-ok';

  if (schedules.length === 0 && date) {
    // Fall back to upcoming trips on this route (backend filters past dates and departed times).
    const fallbackParams = new URLSearchParams();
    if (source) fallbackParams.set('source', source);
    if (destination) fallbackParams.set('destination', destination);

    const fallback = await loadSchedules(fallbackParams.toString() ? `?${fallbackParams.toString()}` : '');
    if (fallback && fallback.length > 0) {
      schedules = fallback;
      const nextDate = fallback
        .map(schedule => schedule.travelDate)
        .filter(d => d >= date)
        .sort()[0] || fallback[0].travelDate;
      statusText = `No buses found for ${date}. Showing next available date ${nextDate}.`;
      statusClass = 'summary status-err';
    }
  }

  if (!schedules || schedules.length === 0) {
    elements.searchStatus.textContent = statusText;
    elements.searchStatus.className = statusClass;
    return;
  }

  elements.searchStatus.textContent = statusText;
  elements.searchStatus.className = statusClass;
  const headerLabel = (source && destination) ? `${source} → ${destination}`
    : source ? `From ${source}`
    : destination ? `To ${destination}`
    : 'All routes';
  elements.busListCopy.textContent = `${headerLabel} | ${schedules.length} option(s) available.`;
  setFlowStep('buses', 'Bus List Page ready. Choose one schedule to continue.');
});

elements.bookingForm.addEventListener('submit', async event => {
  event.preventDefault();
  if (!state.selectedSchedule || !state.selectedSeat) return;
  state.pendingTraveller = {
    passengerName: document.getElementById('book-name').value.trim(),
    passengerPhone: document.getElementById('book-phone').value.trim(),
    paymentMode: document.getElementById('book-payment').value
  };
  state.paymentDraft = null;
  state.confirmation = null;
  renderPaymentSummary();
  refreshPaymentAction();
  setFlowStep('payment', 'Payment Page ready. Review the trip and continue.');
});

elements.paymentActionBtn.addEventListener('click', handlePaymentAction);

document.getElementById('back-to-search').addEventListener('click', () => {
  resetBookingFlow({ goToSearch: true });
});

document.getElementById('back-to-buses').addEventListener('click', () => {
  stopSeatPolling();
  setFlowStep('buses', 'Bus List Page ready. Choose another schedule if needed.');
});

document.getElementById('back-to-seats').addEventListener('click', async () => {
  if (state.pendingTraveller?.paymentMode === 'ONLINE' && state.paymentDraft?.bookingId) {
    await releasePendingLock();
    state.paymentDraft = null;
  }
  elements.paymentStatus.textContent = '';
  refreshPaymentAction();
  if (state.selectedSchedule) {
    await loadSeats(state.selectedSchedule.id, true, true);
    elements.bookingStatus.textContent = 'Returned to Seat Selection Page.';
    elements.bookingStatus.className = 'summary status-ok';
  }
});

document.getElementById('book-another-btn').addEventListener('click', () => {
  resetBookingFlow();
});

elements.todayDateBtn.addEventListener('click', () => setJourneyDate(0));

elements.tomorrowDateBtn.addEventListener('click', () => setJourneyDate(1));

elements.travelDate.addEventListener('change', refreshJourneyDateUI);

elements.dateContent.addEventListener('click', () => {
  if (typeof elements.travelDate.showPicker === 'function') {
    elements.travelDate.showPicker();
    return;
  }
  elements.travelDate.focus();
});

// ── Tab Navigation ───────────────────────────────────────────────────────────

function switchMainTab(tabName) {
  document.querySelectorAll('.main-tab-btn').forEach(btn => {
    btn.classList.toggle('active', btn.dataset.tab === tabName);
  });
  ['bus', 'marriage', 'tourism'].forEach(tab => {
    document.getElementById(`tab-${tab}`).classList.toggle('hidden', tab !== tabName);
  });
  if (tabName === 'marriage' && isAdmin()) loadAdminMarriageInquiries();
  if (tabName === 'tourism'  && isAdmin()) loadAdminTourismInquiries();
}

document.querySelectorAll('.main-tab-btn').forEach(btn => {
  btn.addEventListener('click', () => switchMainTab(btn.dataset.tab));
});

// ── Marriage Booking ─────────────────────────────────────────────────────────

const MARRIAGE_MIN_RATE = 180;
const MARRIAGE_MAX_RATE = 250;
const MARRIAGE_MAX_KM   = 175;
const MARRIAGE_VALID_MONTHS = new Set([3, 4, 5, 6, 10, 11, 12]);

function marriageSeasonCheck(dateValue) {
  if (!dateValue) return false;
  const month = parseIsoDate(dateValue).getMonth() + 1;
  return MARRIAGE_VALID_MONTHS.has(month);
}

function renderMarriageCalcResult(km) {
  const result = document.getElementById('calc-result');
  if (!km || km < 1 || km > MARRIAGE_MAX_KM) {
    result.classList.add('hidden');
    return;
  }
  document.getElementById('calc-min').textContent = `Rs ${(MARRIAGE_MIN_RATE * km).toLocaleString('en-IN')}`;
  document.getElementById('calc-max').textContent = `Rs ${(MARRIAGE_MAX_RATE * km).toLocaleString('en-IN')}`;
  result.classList.remove('hidden');
}

document.getElementById('calc-distance').addEventListener('input', event => {
  renderMarriageCalcResult(Number(event.target.value));
});

document.getElementById('mar-distance').addEventListener('input', event => {
  const km = Number(event.target.value);
  document.getElementById('calc-distance').value = km || '';
  renderMarriageCalcResult(km);
});

document.getElementById('mar-date').addEventListener('change', event => {
  const hint = event.target.closest('label').querySelector('.field-hint');
  const ok = marriageSeasonCheck(event.target.value);
  if (hint) {
    hint.textContent = ok
      ? 'Date is within the available season.'
      : 'Must be in Mar–Jun or Oct–Dec';
    hint.style.color = ok ? 'var(--teal)' : 'var(--accent)';
  }
});

document.getElementById('marriage-inquiry-form').addEventListener('submit', async event => {
  event.preventDefault();
  const statusEl = document.getElementById('marriage-status');
  const dateValue = document.getElementById('mar-date').value;

  if (!marriageSeasonCheck(dateValue)) {
    statusEl.textContent = 'Wedding date must fall in March–June or October–December.';
    statusEl.className = 'summary status-err';
    return;
  }

  const distance = Number(document.getElementById('mar-distance').value);
  if (distance > MARRIAGE_MAX_KM) {
    statusEl.textContent = `Maximum distance is ${MARRIAGE_MAX_KM} km.`;
    statusEl.className = 'summary status-err';
    return;
  }

  const payload = {
    contactName:    document.getElementById('mar-name').value.trim(),
    contactPhone:   document.getElementById('mar-phone').value.trim(),
    pickupLocation: document.getElementById('mar-pickup').value.trim(),
    dropLocation:   document.getElementById('mar-drop').value.trim(),
    distanceKm:     distance,
    weddingDate:    dateValue,
    message:        document.getElementById('mar-message').value.trim() || null
  };

  statusEl.textContent = 'Submitting inquiry…';
  statusEl.className = 'summary';

  try {
    const res = await api('/api/marriage/inquiries', {
      method: 'POST',
      body: JSON.stringify(payload)
    });
    statusEl.textContent =
      `Inquiry #${res.id} submitted! We will call you on ${res.contactPhone} to confirm. ` +
      `Estimated fare: Rs ${res.estimatedMinFare.toLocaleString('en-IN')} – Rs ${res.estimatedMaxFare.toLocaleString('en-IN')} (negotiable).`;
    statusEl.className = 'summary status-ok';
    event.target.reset();
    document.getElementById('calc-result').classList.add('hidden');
    if (isAdmin()) loadAdminMarriageInquiries();
  } catch (err) {
    statusEl.textContent = err.message;
    statusEl.className = 'summary status-err';
  }
});

function renderAdminMarriageInquiries(inquiries) {
  const listEl = document.getElementById('admin-marriage-list');
  if (!inquiries.length) {
    listEl.innerHTML = '<div class="item muted">No marriage inquiries yet.</div>';
    return;
  }
  listEl.innerHTML = inquiries.map(inq => `
    <div class="item">
      <div class="row">
        <strong>${e(inq.pickupLocation)} → ${e(inq.dropLocation)}</strong>
        <span class="info-pill marriage-pill">${e(inq.status)}</span>
      </div>
      <div class="row muted">
        <span>${e(inq.contactName)} | ${e(inq.contactPhone)}</span>
        <span>${e(inq.distanceKm)} km | Wedding ${formatDisplayDate(inq.weddingDate)}</span>
      </div>
      <div class="row muted">
        <span>Rs ${Number(inq.estimatedMinFare).toLocaleString('en-IN')} – Rs ${Number(inq.estimatedMaxFare).toLocaleString('en-IN')} (negotiable)</span>
        <span>Received ${formatDateTime(inq.createdAt)}</span>
      </div>
      ${inq.message ? `<div class="row muted"><span class="marriage-msg">"${e(inq.message)}"</span></div>` : ''}
    </div>
  `).join('');
}

async function loadAdminMarriageInquiries() {
  if (!isAdmin()) return;
  try {
    const data = await api('/api/admin/marriage/inquiries', { auth: true });
    renderAdminMarriageInquiries(data);
  } catch (err) {
    document.getElementById('admin-marriage-list').innerHTML =
      `<div class="item muted">${err.message}</div>`;
  }
}

document.getElementById('admin-marriage-refresh')?.addEventListener('click', () => {
  loadAdminMarriageInquiries();
});

// ── Tourism Booking ───────────────────────────────────────────────────────────

const TOURISM_RATE_PER_KM = 5;
const TOURISM_CIRCUITS = {
  'Bodh Gaya': 125,
  'Rajgir':    100,
  'Nalanda':    95,
  'Vaishali':   60,
  'Pawapuri':   95
};

function tourismFare(km) {
  return TOURISM_RATE_PER_KM * km;
}

function updateTourismTotal() {
  const circuitEl = document.getElementById('tour-circuit');
  const groupEl   = document.getElementById('tour-group');
  const totalBox  = document.getElementById('tour-total-display');
  const totalAmt  = document.getElementById('tour-total-amount');

  const km      = TOURISM_CIRCUITS[circuitEl?.value] || 0;
  const group   = Number(groupEl?.value) || 0;
  const perSeat = tourismFare(km);

  if (km && group >= 1) {
    totalAmt.textContent = `Rs ${(perSeat * group).toLocaleString('en-IN')} (Rs ${perSeat.toLocaleString('en-IN')} × ${group})`;
    totalBox.classList.remove('hidden');
  } else {
    totalBox.classList.add('hidden');
  }
}

function showTourismCalcPanel(circuit, km) {
  const panel = document.getElementById('tourism-calc-result');
  document.getElementById('tourism-calc-circuit').textContent = `${circuit} — ${km} km`;
  document.getElementById('tourism-calc-fare').textContent    = `Rs ${tourismFare(km).toLocaleString('en-IN')}`;
  panel.classList.remove('hidden');
}

// Circuit card "Select Circuit" buttons
document.querySelectorAll('.circuit-select-btn').forEach(btn => {
  btn.addEventListener('click', () => {
    const circuit = btn.dataset.circuit;
    const km      = Number(btn.dataset.km);

    // Highlight selected card
    document.querySelectorAll('.circuit-card').forEach(c => c.classList.remove('selected'));
    btn.closest('.circuit-card').classList.add('selected');

    // Pre-fill form select
    const sel = document.getElementById('tour-circuit');
    if (sel) sel.value = circuit;

    showTourismCalcPanel(circuit, km);
    updateTourismTotal();

    // Smooth scroll to form
    document.getElementById('tourism-inquiry-form')?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
  });
});

document.getElementById('tour-circuit')?.addEventListener('change', () => {
  const circuit = document.getElementById('tour-circuit').value;
  const km      = TOURISM_CIRCUITS[circuit];
  if (km) {
    // Sync card highlight
    document.querySelectorAll('.circuit-card').forEach(c => {
      c.classList.toggle('selected', c.dataset.circuit === circuit);
    });
    showTourismCalcPanel(circuit, km);
  } else {
    document.getElementById('tourism-calc-result')?.classList.add('hidden');
    document.querySelectorAll('.circuit-card').forEach(c => c.classList.remove('selected'));
  }
  updateTourismTotal();
});

document.getElementById('tour-group')?.addEventListener('input', updateTourismTotal);

document.getElementById('tourism-inquiry-form')?.addEventListener('submit', async event => {
  event.preventDefault();
  const statusEl = document.getElementById('tourism-status');

  const dateValue = document.getElementById('tour-date').value;
  if (dateValue && dateValue < new Date().toISOString().slice(0, 10)) {
    statusEl.textContent = 'Travel date cannot be in the past.';
    statusEl.className = 'summary status-err';
    return;
  }

  const circuit = document.getElementById('tour-circuit').value;
  const payload = {
    contactName:  document.getElementById('tour-name').value.trim(),
    contactPhone: document.getElementById('tour-phone').value.trim(),
    circuit,
    distanceKm:   TOURISM_CIRCUITS[circuit] || null,
    travelDate:   dateValue,
    groupSize:    Number(document.getElementById('tour-group').value),
    message:      document.getElementById('tour-message').value.trim() || null
  };

  statusEl.textContent = 'Submitting inquiry…';
  statusEl.className = 'summary';

  try {
    const res = await api('/api/tourism/inquiries', {
      method: 'POST',
      body: JSON.stringify(payload)
    });
    const total = (Number(res.estimatedFare) * res.groupSize).toLocaleString('en-IN');
    statusEl.textContent =
      `Inquiry #${res.id} submitted! Circuit: ${res.circuit} | ${res.groupSize} pax | ` +
      `Fare: Rs ${Number(res.estimatedFare).toLocaleString('en-IN')}/seat | Est. total: Rs ${total}. ` +
      `We will call ${res.contactPhone} to confirm.`;
    statusEl.className = 'summary status-ok';
    event.target.reset();
    document.getElementById('tourism-calc-result')?.classList.add('hidden');
    document.getElementById('tour-total-display')?.classList.add('hidden');
    document.querySelectorAll('.circuit-card').forEach(c => c.classList.remove('selected'));
    if (isAdmin()) loadAdminTourismInquiries();
  } catch (err) {
    statusEl.textContent = err.message;
    statusEl.className = 'summary status-err';
  }
});

function renderAdminTourismInquiries(inquiries) {
  const listEl = document.getElementById('admin-tourism-list');
  if (!inquiries.length) {
    listEl.innerHTML = '<div class="item muted">No tourism inquiries yet.</div>';
    return;
  }
  listEl.innerHTML = inquiries.map(inq => `
    <div class="item">
      <div class="row">
        <strong>${e(inq.circuit)}</strong>
        <span class="info-pill tourism-pill">${e(inq.status)}</span>
      </div>
      <div class="row muted">
        <span>${e(inq.contactName)} | ${e(inq.contactPhone)}</span>
        <span>${e(inq.distanceKm)} km | ${e(inq.groupSize)} pax | ${formatDisplayDate(inq.travelDate)}</span>
      </div>
      <div class="row muted">
        <span>Rs ${Number(inq.estimatedFare).toLocaleString('en-IN')}/seat — Est. total Rs ${(Number(inq.estimatedFare) * inq.groupSize).toLocaleString('en-IN')}</span>
        <span>Received ${formatDateTime(inq.createdAt)}</span>
      </div>
      ${inq.message ? `<div class="row muted"><span class="tourism-msg">"${e(inq.message)}"</span></div>` : ''}
    </div>
  `).join('');
}

async function loadAdminTourismInquiries() {
  if (!isAdmin()) return;
  try {
    const data = await api('/api/admin/tourism/inquiries', { auth: true });
    renderAdminTourismInquiries(data);
  } catch (err) {
    const el = document.getElementById('admin-tourism-list');
    if (el) el.innerHTML = `<div class="item muted">${err.message}</div>`;
  }
}

document.getElementById('admin-tourism-refresh')?.addEventListener('click', () => {
  loadAdminTourismInquiries();
});

// ── Boot ──────────────────────────────────────────────────────────────────────

if (!elements.travelDate.value) {
  setJourneyDate(0);
} else {
  refreshJourneyDateUI();
}

renderPaymentSummary();
refreshPaymentAction();
updateJourneySummary();
updateAuthStatus();
loadRoutes();
loadTourismRoutes();
setFlowStep('search', 'Start by searching a route.');
