// =============================================================================
// EventTick Pro — Poster-First Live Event Ticketing Application
// API Gateway: http://localhost:8090
// Keycloak:    http://localhost:8091 (realm: ticketing, client: ticketing-client)
// =============================================================================

const API_BASE_URL = 'http://localhost:8090/api/v1';
const ORDERS_API_URL = 'http://localhost:8090/orders';

let keycloak = null;
let currentEventPrice = 0;
let currentMaxSeats = 10;
let featuredEventId = 1;
let fetchedEvents = [];
let activeCategory = 'all';
let bookingTimeout = null;
let lastFocusedElement = null;

// ---------------------------------------------------------------------------
// Helpers: Currency, Escaping & Friendly Error Messages
// ---------------------------------------------------------------------------
function formatCurrency(amount) {
    if (amount === null || amount === undefined || Number.isNaN(Number(amount))) {
        return '0 ₫';
    }
    return Number(amount).toLocaleString('vi-VN') + ' ₫';
}

function escapeHtml(value) {
    return String(value ?? '')
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#39;');
}

function showNotification(elementId, message, type = 'info') {
    const el = document.getElementById(elementId);
    if (!el) return;
    el.textContent = message;
    el.className = `message ${type}`;
    el.classList.remove('hidden');
    if (type === 'success') {
        setTimeout(() => el.classList.add('hidden'), 8000);
    }
}

function hideNotification(elementId) {
    const el = document.getElementById(elementId);
    if (el) el.classList.add('hidden');
}

function getFriendlyErrorMessage(errText, defaultMsg = 'Something went wrong. Please try again.') {
    if (!errText) return defaultMsg;

    try {
        const errObj = JSON.parse(errText);
        if (errObj && typeof errObj === 'object') {
            const message = errObj.message || errObj.error || errObj.errorMessage;
            if (message && message !== 'No message available' && message !== 'Internal Server Error') {
                return message;
            }
        }
    } catch (_) {
        // Fallback to plain text handling
    }

    if (errText.includes('<html') || errText.includes('<!DOCTYPE') || errText.includes('whitelabel')) {
        return defaultMsg;
    }

    if (errText.length < 140 && !errText.includes('{')) {
        return errText;
    }

    return defaultMsg;
}

function setLoading(btn, loading, originalLabel) {
    if (!btn) return;
    btn.disabled = loading;
    const span = btn.querySelector('span');
    if (span) {
        span.textContent = loading ? 'Processing...' : originalLabel;
    } else {
        btn.textContent = loading ? 'Processing...' : originalLabel;
    }
}

// ---------------------------------------------------------------------------
// Per-Event Visual Identity & Storytelling Profiles
// ---------------------------------------------------------------------------
function getEventVisualProfile(event) {
    const title = String(event?.event || '').toUpperCase();
    const venueName = String(event?.venue?.name || '').toUpperCase();
    const id = Math.abs(Number(event?.eventId) || 0);

    if (title.includes('OPERA') || venueName.includes('OPERA') || title.includes('CLOUD NATIVE NIGHT')) {
        return {
            theme: 'night',
            categoryKey: 'tech',
            tag: 'Evening Showcase',
            image: 'assets/event-opera-night.svg',
            description: 'An atmospheric after-hours gathering beneath the velvet balconies of Hanoi Opera House — uniting candid engineering stories, live demos, and twilight hospitality.',
            tagline: 'After-hours keynote salon & live demos under golden opera-house lights.',
            highlights: ['Main Hall Session', 'Twilight Reception', 'Instant E-Pass']
        };
    }

    if (title.includes('SUMMIT') || title.includes('JAVA') || title.includes('TECH') || title.includes('CONF') || title.includes('ARCHITECT')) {
        return {
            theme: 'summit',
            categoryKey: 'tech',
            tag: 'Flagship Summit',
            image: 'assets/event-summit.svg',
            description: 'Step into Vietnam\'s flagship architecture stage — deep-dive keynotes, real-world production postmortems, and hands-on sessions built for ambitious engineering teams.',
            tagline: 'Full-day engineering keynotes, live architecture labs, and builder meetups.',
            highlights: ['Keynote Stage', 'Live Q&A Sessions', 'Verified E-Pass']
        };
    }

    if (title.includes('FEST') || title.includes('ROCK') || title.includes('CONCERT') || title.includes('EDM') || title.includes('MUSIC')) {
        return {
            theme: 'concert',
            categoryKey: 'concert',
            tag: 'Live Concert',
            image: 'assets/event-festival.svg',
            description: 'Electric stadium acoustics, soaring spotlights, and thousands of fans singing in unison. Lock in your section before the final wave of tickets disappears.',
            tagline: 'High-energy stadium concert with full lighting production and live band.',
            highlights: ['Main Arena Access', 'Doors Open 18:00', 'Instant E-Pass']
        };
    }

    const fallbacks = [
        {
            theme: 'stage',
            categoryKey: 'concert',
            tag: 'Special Premiere',
            image: 'assets/event-gala.svg',
            description: 'An intimate live stage premiere designed for close-up storytelling, sculptural lighting, and an unforgettable evening from curtain rise to final encore.',
            tagline: 'Curated theater premiere with sculptural lighting and intimate seating.',
            highlights: ['Reserved Seating', 'Premiere Access', 'Verified E-Pass']
        },
        {
            theme: 'concert',
            categoryKey: 'concert',
            tag: 'Live Experience',
            image: 'assets/event-festival.svg',
            description: 'Feel the pulse of a live crowd under sweeping spotlights. Reserve verified passes directly and step straight through the gate.',
            tagline: 'Unforgettable live production with real-time seat confirmation.',
            highlights: ['Live Stage', 'Fast Gate Entry', 'Verified E-Pass']
        },
        {
            theme: 'night',
            categoryKey: 'concert',
            tag: 'Featured Evening',
            image: 'assets/event-opera-night.svg',
            description: 'A signature evening performance set inside a landmark venue. Experience crisp acoustics and warm ambience curated for discerning guests.',
            tagline: 'Signature evening showcase inside a landmark cultural hall.',
            highlights: ['Landmark Venue', 'Evening Program', 'Verified E-Pass']
        },
        {
            theme: 'summit',
            categoryKey: 'tech',
            tag: 'Featured Event',
            image: 'assets/event-summit.svg',
            description: 'Join creators, leaders, and innovators for an inspiring live session featuring fresh perspectives and real-world showcases.',
            tagline: 'Curated main-stage experience with live interactive sessions.',
            highlights: ['Main Stage', 'Community Lounge', 'Verified E-Pass']
        }
    ];

    return fallbacks[id % fallbacks.length];
}

function resolveVenueLabel(venue) {
    if (!venue) return 'Main Venue';
    return venue.address ? `${venue.name}, ${venue.address}` : venue.name;
}

function resolveAvailableSeats(event) {
    if (typeof event.leftCapacity === 'number') return event.leftCapacity;
    if (typeof event.capacity === 'number') return event.capacity;
    return 0;
}

function resolveTotalSeats(event, availableSeats) {
    if (typeof event.totalCapacity === 'number' && event.totalCapacity > 0) {
        return event.totalCapacity;
    }
    if (event.venue && typeof event.venue.totalCapacity === 'number' && event.venue.totalCapacity > 0) {
        return event.venue.totalCapacity;
    }
    return Math.max(availableSeats, 100);
}

// ---------------------------------------------------------------------------
// Application Bootstrap
// ---------------------------------------------------------------------------
document.addEventListener('DOMContentLoaded', async () => {
    // 1. Keycloak Silent SSO
    try {
        if (typeof Keycloak !== 'undefined') {
            keycloak = new Keycloak({
                url: 'http://localhost:8091',
                realm: 'ticketing',
                clientId: 'ticketing-client'
            });

            const authenticated = await keycloak.init({ onLoad: 'check-sso' });

            if (authenticated) {
                document.getElementById('btn-login').style.display = 'none';
                document.getElementById('user-info').classList.remove('hidden');
                document.getElementById('btn-nav-orders').style.display = 'inline-flex';

                const token = keycloak.tokenParsed || {};
                const username = token.preferred_username || token.email || 'User';
                document.getElementById('user-name').textContent = username;

                const roles = token.realm_access?.roles || [];
                if (roles.includes('ADMIN') || roles.includes('admin')) {
                    document.getElementById('btn-nav-admin').style.display = 'inline-flex';
                }

                const identityBadge = document.getElementById('dev-active-identity');
                if (identityBadge) {
                    identityBadge.textContent = `${username} (${token.email || 'authenticated'})`;
                }
            } else {
                document.getElementById('btn-login').style.display = 'inline-flex';
                document.getElementById('user-info').classList.add('hidden');
            }
        }
    } catch (e) {
        console.warn('Keycloak unavailable — running in guest mode:', e.message);
    }

    // 2. Auth Actions
    document.getElementById('btn-login').addEventListener('click', () => {
        if (keycloak) keycloak.login();
    });

    document.getElementById('btn-logout').addEventListener('click', () => {
        if (keycloak) keycloak.logout({ redirectUri: window.location.origin + window.location.pathname });
    });

    const fetchWithAuth = async (url, options = {}) => {
        if (keycloak && keycloak.authenticated) {
            try {
                await keycloak.updateToken(30);
            } catch (e) {
                console.warn('Token refresh skipped:', e);
            }
            options.headers = {
                ...options.headers,
                'Authorization': `Bearer ${keycloak.token}`
            };
        }
        return fetch(url, options);
    };

    // 3. Hero Spotlight + Interactive Lineup Switcher
    const heroBanner = document.getElementById('hero-banner');
    const heroBgImg = document.getElementById('hero-bg-img');
    const heroLineup = document.getElementById('hero-lineup');
    const eventsGrid = document.getElementById('events-grid');
    const catalogCount = document.getElementById('catalog-count');

    function renderHeroLineup(events) {
        heroLineup.innerHTML = '';
        events.slice(0, 4).forEach(ev => {
            const profile = getEventVisualProfile(ev);
            const seatsLeft = resolveAvailableSeats(ev);
            const isActive = Number(ev.eventId) === Number(featuredEventId);

            const btn = document.createElement('button');
            btn.type = 'button';
            btn.className = `lineup-item${isActive ? ' active' : ''}`;
            btn.setAttribute('data-theme', profile.theme);
            btn.setAttribute('aria-pressed', String(isActive));
            btn.innerHTML = `
                <img class="lineup-thumb" src="${profile.image}" alt="" aria-hidden="true">
                <span class="lineup-info">
                    <span class="lineup-title">${escapeHtml(ev.event)}</span>
                    <span class="lineup-meta">${escapeHtml(formatCurrency(ev.ticketPrice))} · ${seatsLeft > 0 ? seatsLeft.toLocaleString('vi-VN') + ' left' : 'Sold out'}</span>
                </span>
            `;
            btn.addEventListener('click', () => selectFeaturedEvent(ev.eventId));
            heroLineup.appendChild(btn);
        });
    }

    function selectFeaturedEvent(eventId) {
        const event = fetchedEvents.find(ev => Number(ev.eventId) === Number(eventId));
        if (!event) return;

        featuredEventId = event.eventId;
        const profile = getEventVisualProfile(event);
        const seatsLeft = resolveAvailableSeats(event);

        heroBanner.setAttribute('data-theme', profile.theme);
        if (heroBgImg.getAttribute('src') !== profile.image) {
            heroBgImg.classList.add('is-switching');
            setTimeout(() => {
                heroBgImg.setAttribute('src', profile.image);
                heroBgImg.classList.remove('is-switching');
            }, 140);
        }

        document.getElementById('hero-category-label').textContent = profile.tag;
        document.getElementById('hero-title').textContent = event.event || 'Featured Live Event';
        document.getElementById('hero-desc').textContent = profile.description;
        document.getElementById('hero-venue').textContent = resolveVenueLabel(event.venue);
        document.getElementById('hero-capacity').textContent = seatsLeft > 0
            ? `${seatsLeft.toLocaleString('vi-VN')} seats left`
            : 'Sold out';
        document.getElementById('hero-price').textContent = `From ${formatCurrency(event.ticketPrice)}`;

        const highlightsEl = document.getElementById('hero-highlights');
        highlightsEl.innerHTML = profile.highlights
            .map(item => `<span class="highlight-chip">${escapeHtml(item)}</span>`)
            .join('');

        renderHeroLineup(fetchedEvents);
    }

    function applyFiltersAndRender() {
        const query = document.getElementById('search-input').value.toLowerCase().trim();
        const filtered = fetchedEvents.filter(ev => {
            const matchesQuery = !query
                || (ev.event && ev.event.toLowerCase().includes(query))
                || (ev.venue?.name && ev.venue.name.toLowerCase().includes(query))
                || (ev.venue?.address && ev.venue.address.toLowerCase().includes(query));

            if (!matchesQuery) return false;
            if (activeCategory === 'available') return resolveAvailableSeats(ev) > 0;
            if (activeCategory === 'tech' || activeCategory === 'concert') {
                return getEventVisualProfile(ev).categoryKey === activeCategory;
            }
            return true;
        });

        renderEventCards(filtered);
    }

    const fetchAndRenderEvents = async () => {
        try {
            const response = await fetch(`${API_BASE_URL}/inventory/events`);
            if (!response.ok) throw new Error(`Gateway returned HTTP ${response.status}`);

            fetchedEvents = await response.json();
            if (fetchedEvents.length > 0) {
                const exists = fetchedEvents.some(ev => Number(ev.eventId) === Number(featuredEventId));
                const initialId = exists
                    ? featuredEventId
                    : (fetchedEvents.find(ev => resolveAvailableSeats(ev) > 0) || fetchedEvents[0]).eventId;
                selectFeaturedEvent(initialId);
            }
            applyFiltersAndRender();
        } catch (error) {
            catalogCount.textContent = '0';
            eventsGrid.innerHTML = `
                <div class="empty-state">
                    <svg aria-hidden="true" width="36" height="36" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                        <circle cx="12" cy="12" r="10"></circle>
                        <line x1="12" y1="8" x2="12" y2="12"></line>
                        <line x1="12" y1="16" x2="12.01" y2="16"></line>
                    </svg>
                    <p style="color: var(--error); font-weight: 600;">Unable to load live events (${escapeHtml(error.message)})</p>
                    <p style="font-size: 0.86rem;">Verify that API Gateway (:8090) and Inventory Service (:8080) are running.</p>
                </div>`;
        }
    };

    window.refreshEventsCatalog = async () => {
        eventsGrid.innerHTML = `
            <div class="loading-state">
                <div class="spinner" aria-hidden="true"></div>
                <p>Syncing live seat inventory...</p>
            </div>`;
        await fetchAndRenderEvents();
    };

    function renderEventCards(events) {
        catalogCount.textContent = String(events ? events.length : 0);

        if (!events || events.length === 0) {
            eventsGrid.innerHTML = `
                <div class="empty-state">
                    <svg aria-hidden="true" width="34" height="34" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
                        <circle cx="11" cy="11" r="8"></circle>
                        <line x1="21" y1="21" x2="16.65" y2="16.65"></line>
                    </svg>
                    <p>No events matched your search or filter.</p>
                </div>`;
            return;
        }

        eventsGrid.innerHTML = '';
        events.forEach(event => {
            const profile = getEventVisualProfile(event);
            const seatsLeft = resolveAvailableSeats(event);
            const totalSeats = resolveTotalSeats(event, seatsLeft);
            const ratioPercent = seatsLeft <= 0
                ? 0
                : Math.min(100, Math.max(8, Math.round((seatsLeft / totalSeats) * 100)));

            const isSoldOut = seatsLeft <= 0;
            const isLowStock = !isSoldOut && seatsLeft <= 20;
            const badgeClass = isSoldOut ? 'sold-out' : (isLowStock ? 'low-stock' : '');
            const badgeLabel = isSoldOut
                ? 'SOLD OUT'
                : `${seatsLeft.toLocaleString('vi-VN')} LEFT`;

            const card = document.createElement('article');
            card.className = 'event-card';
            card.setAttribute('data-theme', profile.theme);
            card.innerHTML = `
                <div class="event-card-media" onclick="openBookingModal(${Number(event.eventId)}, this)">
                    <img class="event-poster-img" src="${profile.image}" alt="${escapeHtml(event.event)}" loading="lazy">
                    <div class="event-media-scrim" aria-hidden="true"></div>
                    <div class="event-media-top">
                        <span class="event-category-tag">${escapeHtml(profile.tag)}</span>
                        <span class="event-stock-badge ${badgeClass}">${badgeLabel}</span>
                    </div>
                </div>
                <div class="event-card-body">
                    <h3 class="event-card-title">${escapeHtml(event.event)}</h3>
                    <p class="event-card-tagline">${escapeHtml(profile.tagline)}</p>
                    <p class="event-card-venue">
                        <svg aria-hidden="true" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                            <path d="M21 10c0 7-9 13-9 13s-9-6-9-13a9 9 0 0 1 18 0z"></path>
                            <circle cx="12" cy="10" r="3"></circle>
                        </svg>
                        <span>${escapeHtml(resolveVenueLabel(event.venue))}</span>
                    </p>
                    <div class="capacity-meta">
                        <span>Seats remaining</span>
                        <span class="mono-value">${seatsLeft.toLocaleString('vi-VN')} / ${totalSeats.toLocaleString('vi-VN')}</span>
                    </div>
                    <div class="capacity-progress-bar" role="progressbar" aria-valuenow="${seatsLeft}" aria-valuemin="0" aria-valuemax="${totalSeats}" aria-label="Remaining seats for ${escapeHtml(event.event)}">
                        <div class="capacity-progress-fill ${isSoldOut ? 'sold-out' : ''}" style="width: ${ratioPercent}%"></div>
                    </div>
                    <div class="event-card-footer">
                        <div class="price-block">
                            <span class="price-caption">From</span>
                            <span class="event-price">${formatCurrency(event.ticketPrice)}</span>
                        </div>
                        <button type="button" class="btn-book-card" onclick="openBookingModal(${Number(event.eventId)}, this)" ${isSoldOut ? 'disabled' : ''}>
                            <span>${isSoldOut ? 'Sold Out' : 'Reserve Pass'}</span>
                        </button>
                    </div>
                </div>
            `;
            eventsGrid.appendChild(card);
        });
    }

    await fetchAndRenderEvents();

    // 4. Search & Category Filter Listeners
    document.getElementById('search-input').addEventListener('input', applyFiltersAndRender);

    const pillButtons = document.querySelectorAll('.pill-btn');
    pillButtons.forEach(pill => {
        pill.addEventListener('click', () => {
            pillButtons.forEach(p => {
                p.classList.remove('active');
                p.setAttribute('aria-selected', 'false');
            });
            pill.classList.add('active');
            pill.setAttribute('aria-selected', 'true');
            activeCategory = pill.dataset.category || 'all';
            applyFiltersAndRender();
        });
    });

    // 5. Primary Tab Navigation
    const navButtons = document.querySelectorAll('.nav-btn');
    const tabContents = document.querySelectorAll('.tab-content');

    function activateTab(targetId) {
        navButtons.forEach(b => b.classList.toggle('active', b.dataset.target === targetId));
        tabContents.forEach(section => {
            const isMatch = section.id === targetId;
            section.classList.toggle('active', isMatch);
            section.classList.toggle('hidden', !isMatch);
        });
        hideNotification('booking-message');
        hideNotification('orders-feedback');
        hideNotification('admin-message');

        if (targetId === 'orders-section') {
            loadOrdersForCurrentUser();
        }
    }

    navButtons.forEach(btn => {
        btn.addEventListener('click', () => activateTab(btn.dataset.target));
    });

    document.getElementById('brand-home-link').addEventListener('click', (e) => {
        e.preventDefault();
        activateTab('explore-section');
    });

    // 6. Event-Themed Booking Pass Modal
    const bookingModal = document.getElementById('booking-modal');
    const bookingForm = document.getElementById('booking-form');

    window.openBookingModal = async (eventId, triggerEl = null) => {
        const safeEventId = Number(eventId || featuredEventId || 1);
        lastFocusedElement = triggerEl || document.activeElement;
        hideNotification('booking-message');

        try {
            const res = await fetch(`${API_BASE_URL}/inventory/event/${safeEventId}`);
            if (!res.ok) throw new Error('Could not retrieve latest seat inventory for this event.');

            const eventData = await res.json();
            const profile = getEventVisualProfile(eventData);
            const seatsLeft = resolveAvailableSeats(eventData);

            currentEventPrice = Number(eventData.ticketPrice) || 0;
            currentMaxSeats = Math.max(1, Math.min(10, seatsLeft));

            bookingModal.setAttribute('data-theme', profile.theme);
            document.getElementById('modal-poster-img').setAttribute('src', profile.image);
            document.getElementById('modal-category-tag').textContent = profile.tag;
            document.getElementById('modal-event-title').textContent = eventData.event || `Event #${safeEventId}`;
            document.getElementById('modal-event-venue').textContent = resolveVenueLabel(eventData.venue);
            document.getElementById('modal-ticket-price').textContent = formatCurrency(currentEventPrice);
            document.getElementById('modal-event-left').textContent = `${seatsLeft.toLocaleString('vi-VN')} seats left`;
            document.getElementById('book-event-id').value = safeEventId;

            const qtyInput = document.getElementById('ticket-count');
            qtyInput.value = 1;
            qtyInput.max = String(currentMaxSeats);

            const submitBtn = document.getElementById('btn-book');
            submitBtn.disabled = seatsLeft <= 0;
            submitBtn.textContent = seatsLeft <= 0 ? 'Sold Out' : 'Confirm & Lock Seats';

            updateTotalPrice();

            bookingModal.classList.remove('hidden');
            document.body.classList.add('modal-open');
            document.getElementById('btn-modal-close').focus();
        } catch (err) {
            alert(`Unable to open reservation pass: ${err.message}`);
        }
    };

    window.quickBookFeatured = (id) => {
        const targetId = Number(id || featuredEventId || 1);
        window.openBookingModal(targetId, document.getElementById('btn-hero-book'));
    };

    window.adjustQty = (delta) => {
        const input = document.getElementById('ticket-count');
        let next = (parseInt(input.value, 10) || 1) + delta;
        if (next < 1) next = 1;
        if (next > currentMaxSeats) next = currentMaxSeats;
        input.value = next;
        updateTotalPrice();
    };

    function updateTotalPrice() {
        const qty = parseInt(document.getElementById('ticket-count').value, 10) || 1;
        document.getElementById('booking-total-price').textContent = formatCurrency(currentEventPrice * qty);
    }

    window.closeModal = () => {
        bookingModal.classList.add('hidden');
        document.body.classList.remove('modal-open');
        hideNotification('booking-message');
        if (bookingTimeout) {
            clearTimeout(bookingTimeout);
            bookingTimeout = null;
        }
        if (lastFocusedElement && typeof lastFocusedElement.focus === 'function') {
            lastFocusedElement.focus();
        }
    };

    document.addEventListener('keydown', (e) => {
        if (e.key === 'Escape' && !bookingModal.classList.contains('hidden')) {
            window.closeModal();
        }
    });

    bookingForm.addEventListener('submit', async (e) => {
        e.preventDefault();

        if (keycloak && !keycloak.authenticated) {
            if (confirm('Sign in via Keycloak is required to reserve tickets. Redirect to login now?')) {
                keycloak.login();
            }
            return;
        }

        const eventId = parseInt(document.getElementById('book-event-id').value, 10);
        const ticketCount = parseInt(document.getElementById('ticket-count').value, 10);

        const submitBtn = document.getElementById('btn-book');
        setLoading(submitBtn, true, 'Confirm & Lock Seats');
        hideNotification('booking-message');

        try {
            const response = await fetchWithAuth(`${API_BASE_URL}/booking`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ eventId, ticketCount })
            });

            if (!response.ok) {
                const errText = await response.text();
                throw new Error(getFriendlyErrorMessage(errText, 'Reservation failed. Verify seat availability and login status.'));
            }

            await response.json();
            showNotification(
                'booking-message',
                'Seats reserved! Redirecting to My Orders so you can complete payment...',
                'success'
            );

            bookingTimeout = setTimeout(async () => {
                await fetchAndRenderEvents();
                window.closeModal();
                activateTab('orders-section');
            }, 2200);
        } catch (error) {
            showNotification('booking-message', error.message, 'error');
        } finally {
            setLoading(submitBtn, false, 'Confirm & Lock Seats');
        }
    });

    // 7. My Orders Ledger (E-Ticket Pass Cards)
    const fetchOrdersBtn = document.getElementById('btn-fetch-orders');
    const ordersList = document.getElementById('orders-list');

    async function loadOrdersForCurrentUser() {
        hideNotification('orders-feedback');
        setLoading(fetchOrdersBtn, true, 'Refresh Orders');
        ordersList.innerHTML = `
            <div class="loading-state">
                <div class="spinner" aria-hidden="true"></div>
                <p>Loading your booked passes...</p>
            </div>`;

        try {
            const response = await fetchWithAuth(`${ORDERS_API_URL}/history`);
            if (!response.ok) {
                const errText = await response.text();
                throw new Error(getFriendlyErrorMessage(errText, 'Could not load your orders. Please ensure you are signed in.'));
            }

            const orders = await response.json();
            ordersList.innerHTML = '';

            if (!orders || orders.length === 0) {
                ordersList.innerHTML = `
                    <div class="empty-state">
                        <p>You do not have any booked passes yet.</p>
                        <p style="font-size: 0.84rem;">Newly reserved tickets appear within a few seconds. Click Refresh Orders to check again.</p>
                    </div>`;
                return;
            }

            orders.forEach(order => {
                const totalFormatted = formatCurrency(order.totalPrice);
                const dateFormatted = order.placedAt
                    ? new Date(order.placedAt).toLocaleString('vi-VN')
                    : '-';

                const status = (order.status || 'PENDING').toUpperCase();
                const isPaid = status === 'PAID';
                const statusClass = isPaid ? 'status-paid' : 'status-pending';
                const statusLabel = isPaid ? 'PAID' : 'PENDING PAYMENT';

                const matchedEvent = fetchedEvents.find(ev => Number(ev.eventId) === Number(order.eventId));
                const eventTitle = matchedEvent ? matchedEvent.event : `Event #${order.eventId}`;
                const profile = getEventVisualProfile(matchedEvent || { eventId: order.eventId });

                const card = document.createElement('div');
                card.className = 'order-item';
                card.setAttribute('data-theme', profile.theme);
                card.innerHTML = `
                    <img class="order-thumb" src="${profile.image}" alt="${escapeHtml(eventTitle)}" loading="lazy">
                    <div class="order-info">
                        <div class="order-title-row">
                            <strong>${escapeHtml(eventTitle)}</strong>
                            <span class="order-status-badge ${statusClass}">${statusLabel}</span>
                        </div>
                        <div class="order-meta-row">
                            <span>Pass <strong class="mono-value">#${escapeHtml(order.id)}</strong></span>
                            <span>Tickets: <strong class="mono-value">${escapeHtml(order.ticketCount)}</strong></span>
                            <span>Total: <strong class="mono-value">${totalFormatted}</strong></span>
                        </div>
                        <span class="order-date">Reserved: ${escapeHtml(dateFormatted)}</span>
                    </div>
                    <div class="order-actions">
                        ${!isPaid ? `
                            <button type="button" class="btn-pay" id="pay-btn-${Number(order.id)}" onclick="payOrder(${Number(order.id)})">
                                <span>Pay with Stripe</span>
                            </button>
                            <button type="button" class="btn-danger" id="cancel-btn-${Number(order.id)}" onclick="cancelOrder(${Number(order.id)})">
                                <span>Cancel</span>
                            </button>
                        ` : ''}
                    </div>
                `;
                ordersList.appendChild(card);
            });
        } catch (err) {
            ordersList.innerHTML = '';
            showNotification('orders-feedback', err.message, 'error');
        } finally {
            setLoading(fetchOrdersBtn, false, 'Refresh Orders');
        }
    }

    fetchOrdersBtn.addEventListener('click', loadOrdersForCurrentUser);

    window.cancelOrder = async (orderId) => {
        const btn = document.getElementById(`cancel-btn-${orderId}`);
        if (!confirm(`Cancel Order #${orderId}? Your seats will be released immediately.`)) return;

        if (btn) {
            btn.disabled = true;
            btn.textContent = 'Cancelling...';
        }

        try {
            const res = await fetchWithAuth(`${ORDERS_API_URL}/${orderId}/cancel`, { method: 'DELETE' });
            if (!res.ok) {
                const errText = await res.text();
                throw new Error(getFriendlyErrorMessage(errText, 'Failed to cancel order.'));
            }
            showNotification('orders-feedback', `Order #${orderId} cancelled and seats restored.`, 'success');
            loadOrdersForCurrentUser();
            await fetchAndRenderEvents();
        } catch (err) {
            showNotification('orders-feedback', err.message, 'error');
            if (btn) {
                btn.disabled = false;
                btn.textContent = 'Cancel';
            }
        }
    };

    window.payOrder = async (orderId) => {
        const btn = document.getElementById(`pay-btn-${orderId}`);
        if (btn) {
            btn.disabled = true;
            btn.textContent = 'Redirecting...';
        }
        showNotification('orders-feedback', 'Opening secure Stripe Checkout...', 'info');

        try {
            const response = await fetchWithAuth(`${ORDERS_API_URL}/${orderId}/checkout`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' }
            });

            if (!response.ok) {
                const errText = await response.text();
                throw new Error(getFriendlyErrorMessage(errText, 'Could not initialize Stripe checkout session.'));
            }

            const data = await response.json();
            if (data.checkoutUrl) {
                window.location.href = data.checkoutUrl;
            } else {
                throw new Error('Payment server did not return a checkout URL.');
            }
        } catch (err) {
            showNotification('orders-feedback', `Payment Error: ${err.message}`, 'error');
            if (btn) {
                btn.disabled = false;
                btn.textContent = 'Pay with Stripe';
            }
        }
    };

    // 8. Developer Sandbox Popover Toggle
    window.toggleDevDrawer = () => {
        const drawer = document.getElementById('dev-drawer');
        const headerBtn = document.getElementById('btn-dev-header');
        const isHidden = drawer.classList.toggle('hidden');
        if (headerBtn) {
            headerBtn.setAttribute('aria-expanded', String(!isHidden));
        }
    };

    // 9. Admin Event Management Console
    const adminActionSelect = document.getElementById('admin-action-select');
    const adminForm = document.getElementById('admin-form');

    adminActionSelect.addEventListener('change', (e) => {
        const action = e.target.value;
        const isCreate = action === 'create';
        const isDelete = action === 'delete';

        document.getElementById('admin-event-id-group').style.display = isCreate ? 'none' : 'block';
        document.getElementById('admin-venue-id-group').style.display = isCreate ? 'block' : 'none';
        document.querySelector('.name-group').style.display = isDelete ? 'none' : 'block';
        document.querySelectorAll('.capacity-group').forEach(el => {
            el.style.display = isDelete ? 'none' : 'block';
        });
        document.querySelector('.price-group').style.display = isDelete ? 'none' : 'block';

        const eventIdInput = document.getElementById('admin-event-id');
        if (eventIdInput) eventIdInput.required = !isCreate;

        const venueIdInput = document.getElementById('admin-venue-id');
        if (venueIdInput) venueIdInput.required = isCreate;

        ['admin-event-name', 'admin-event-total-cap', 'admin-event-left-cap', 'admin-event-price'].forEach(id => {
            const el = document.getElementById(id);
            if (el) el.required = !isDelete;
        });
    });

    adminForm.addEventListener('submit', async (e) => {
        e.preventDefault();
        const action = adminActionSelect.value;
        const eventId = document.getElementById('admin-event-id').value;
        const venueId = document.getElementById('admin-venue-id').value;
        const submitBtn = document.getElementById('btn-admin-submit');

        const payload = {
            id: eventId ? parseInt(eventId, 10) : null,
            name: document.getElementById('admin-event-name').value.trim(),
            totalCapacity: parseInt(document.getElementById('admin-event-total-cap').value, 10),
            leftCapacity: parseInt(document.getElementById('admin-event-left-cap').value, 10),
            price: parseFloat(document.getElementById('admin-event-price').value)
        };

        let url = `${API_BASE_URL}/inventory/event`;
        let method = 'POST';

        if (action === 'create') {
            url += `/create/venue/${venueId}`;
        } else if (action === 'update') {
            url += `/${eventId}`;
            method = 'PUT';
        } else if (action === 'delete') {
            url += `/${eventId}`;
            method = 'DELETE';
        }

        hideNotification('admin-message');
        setLoading(submitBtn, true, 'Execute Action');

        try {
            const res = await fetchWithAuth(url, {
                method,
                headers: { 'Content-Type': 'application/json' },
                body: method !== 'DELETE' ? JSON.stringify(payload) : undefined
            });

            if (!res.ok) {
                const errText = await res.text();
                throw new Error(getFriendlyErrorMessage(errText, `Failed to ${action} event.`));
            }

            showNotification('admin-message', `Event ${action} operation completed successfully.`, 'success');
            adminForm.reset();
            adminActionSelect.dispatchEvent(new Event('change'));
            await fetchAndRenderEvents();
        } catch (err) {
            showNotification('admin-message', err.message, 'error');
        } finally {
            setLoading(submitBtn, false, 'Execute Action');
        }
    });

    adminActionSelect.dispatchEvent(new Event('change'));

    if (window.location.hash === '#orders' && keycloak && keycloak.authenticated) {
        activateTab('orders-section');
    }
});
