(function () {
    'use strict';

    const state = {
        activeTab: 'home',
        mapId: null,
        map: null,
        busMarker: null,
        pickupMarker: null,
        dropMarker: null,
        routeLayer: null,
        animFrame: null,
        lastAppliedFixMs: 0,
        lastTripId: null,
        hasFittedBounds: false,
        pollTimer: null
    };

    function escapeHtml(s) {
        if (s === null || s === undefined) return '';
        return String(s)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#39;');
    }

    function setText(id, val) {
        const el = document.getElementById(id);
        if (el) el.textContent = (val !== null && val !== undefined && val !== '') ? String(val) : '--';
    }

    function switchTab(tabId) {
        state.activeTab = tabId;
        document.querySelectorAll('.p-pane').forEach(p => {
            p.classList.toggle('active', p.id === 'pane-' + tabId);
        });
        document.querySelectorAll('.p-tab-btn[data-ptab], .p-mob-btn[data-ptab]').forEach(btn => {
            btn.classList.toggle('active', btn.getAttribute('data-ptab') === tabId);
        });
        if (tabId === 'home' && state.map) {
            setTimeout(() => state.map.invalidateSize(), 120);
        }
        if (tabId === 'safety' && state.mapId) {
            loadSafetyHistory();
        }
        if (tabId === 'alerts') {
            loadNotifications();
        }
    }

    function initMap(snapshot) {
        const mapEl = document.getElementById('parentLiveMap');
        if (!mapEl || typeof L === 'undefined' || !state.mapId) return;

        const centerLat = Number(snapshot.pickup_stop_lat || snapshot.drop_stop_lat || 13.9289);
        const centerLon = Number(snapshot.pickup_stop_lon || snapshot.drop_stop_lon || 75.5680);

        const map = L.map(mapEl, { zoomControl: true }).setView([centerLat, centerLon], 13);
        L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
            maxZoom: 19,
            attribution: '&copy; OpenStreetMap contributors'
        }).addTo(map);
        state.map = map;

        renderStaticRouteAndStops(snapshot);
    }

    function renderStaticRouteAndStops(snapshot) {
        if (!state.map || !snapshot) return;
        if (state.routeLayer) {
            state.map.removeLayer(state.routeLayer);
            state.routeLayer = null;
        }
        const group = L.layerGroup().addTo(state.map);
        const pts = [];

        (snapshot.route_stops || []).forEach(st => {
            const lat = Number(st.latitude);
            const lon = Number(st.longitude);
            if (!Number.isFinite(lat) || !Number.isFinite(lon)) return;
            pts.push([lat, lon]);
            L.circleMarker([lat, lon], {
                radius: 5,
                color: '#ffffff',
                weight: 2,
                fillColor: '#0f294a',
                fillOpacity: 0.9
            }).bindTooltip(`${st.stop_order || ''}. ${escapeHtml(st.stop_name)}`, { direction: 'top' }).addTo(group);
        });

        if (pts.length >= 2) {
            L.polyline(pts, { color: '#0f294a', weight: 4, opacity: 0.8 }).addTo(group);
        }

        if (snapshot.pickup_stop_lat != null && snapshot.pickup_stop_lon != null) {
            const pLat = Number(snapshot.pickup_stop_lat);
            const pLon = Number(snapshot.pickup_stop_lon);
            pts.push([pLat, pLon]);
            const pickupIcon = L.divIcon({
                className: 'p-stop-pin',
                html: '<div style="background:#fbbf24;color:#0f294a;width:30px;height:30px;border-radius:50%;border:2.5px solid #0f294a;display:flex;align-items:center;justify-content:center;font-size:13px;box-shadow:0 3px 8px rgba(0,0,0,0.25);"><i class="fa-solid fa-star"></i></div>',
                iconSize: [30, 30],
                iconAnchor: [15, 15]
            });
            L.marker([pLat, pLon], { icon: pickupIcon })
                .bindPopup(`<strong>Pickup Stop</strong><br>${escapeHtml(snapshot.pickup_stop_name || '')}`)
                .addTo(group);
        }

        if (snapshot.drop_stop_lat != null && snapshot.drop_stop_lon != null) {
            const dLat = Number(snapshot.drop_stop_lat);
            const dLon = Number(snapshot.drop_stop_lon);
            pts.push([dLat, dLon]);
            const dropIcon = L.divIcon({
                className: 'p-stop-pin',
                html: '<div style="background:#0f294a;color:#fbbf24;width:28px;height:28px;border-radius:50%;border:2.5px solid #ffffff;display:flex;align-items:center;justify-content:center;font-size:12px;box-shadow:0 3px 8px rgba(0,0,0,0.25);"><i class="fa-solid fa-flag-checkered"></i></div>',
                iconSize: [28, 28],
                iconAnchor: [14, 14]
            });
            L.marker([dLat, dLon], { icon: dropIcon })
                .bindPopup(`<strong>Drop-off Stop</strong><br>${escapeHtml(snapshot.drop_stop_name || '')}`)
                .addTo(group);
        }

        state.routeLayer = group;
        if (!state.hasFittedBounds && pts.length > 0) {
            try {
                state.map.fitBounds(pts, { padding: [36, 36], maxZoom: 15 });
                state.hasFittedBounds = true;
            } catch (_) {}
        }
    }

    function animateBusMarker(targetLat, targetLon) {
        if (!state.map) return;
        const busIcon = L.divIcon({
            className: 'p-bus-pin',
            html: '<div style="background:#15803d;color:#ffffff;width:40px;height:40px;border-radius:50%;border:3px solid #fbbf24;display:flex;align-items:center;justify-content:center;font-size:17px;box-shadow:0 4px 12px rgba(15,41,74,0.38);"><i class="fa-solid fa-bus"></i></div>',
            iconSize: [40, 40],
            iconAnchor: [20, 20]
        });

        if (!state.busMarker) {
            state.busMarker = L.marker([targetLat, targetLon], { icon: busIcon, zIndexOffset: 600 }).addTo(state.map);
            return;
        }

        const start = state.busMarker.getLatLng();
        if (Math.abs(start.lat - targetLat) < 0.000004 && Math.abs(start.lng - targetLon) < 0.000004) return;
        if (state.animFrame) cancelAnimationFrame(state.animFrame);

        const startTime = performance.now();
        const duration = 1800;
        function step(now) {
            const t = Math.min(1, (now - startTime) / duration);
            const ease = t < 0.5 ? 2 * t * t : 1 - Math.pow(-2 * t + 2, 2) / 2;
            state.busMarker.setLatLng([
                start.lat + (targetLat - start.lat) * ease,
                start.lng + (targetLon - start.lng) * ease
            ]);
            if (t < 1) {
                state.animFrame = requestAnimationFrame(step);
            } else {
                state.animFrame = null;
            }
        }
        state.animFrame = requestAnimationFrame(step);
    }

    function renderSafetyBanner(safety) {
        const box = document.getElementById('parentSafetyBanner');
        const titleEl = document.getElementById('safetyBannerTitle');
        const subEl = document.getElementById('safetyBannerSub');
        const pillEl = document.getElementById('safetyBannerPill');
        if (!box) return;

        box.classList.remove('boarded', 'dropped', 'waiting');
        const st = safety && safety.status ? safety.status : 'NOT_BOARDED';

        if (st === 'BOARDED') {
            box.classList.add('boarded');
            titleEl.textContent = 'Child Safely Boarded School Bus';
            subEl.textContent = `Boarded at ${safety.boarded_stop || 'assigned stop'} • Confirmed by ${safety.confirmed_by || 'Driver'}`;
            pillEl.textContent = 'BOARDED';
            pillEl.className = 'p-pill green';
        } else if (st === 'DROPPED_OFF') {
            box.classList.add('dropped');
            titleEl.textContent = 'Child Safely Dropped Off';
            subEl.textContent = `Reached ${safety.dropped_stop || 'drop-off stop'} • Confirmed by ${safety.confirmed_by || 'Driver'}`;
            pillEl.textContent = 'DROPPED OFF';
            pillEl.className = 'p-pill navy';
        } else {
            box.classList.add('waiting');
            titleEl.textContent = 'Awaiting Driver Boarding Confirmation';
            subEl.textContent = 'Driver confirms boarding manually when your child steps onto the bus.';
            pillEl.textContent = 'SCHEDULED';
            pillEl.className = 'p-pill amber';
        }
    }

    function renderSnapshot(data) {
        if (!data || !data.success) return;

        setText('parentBusNumber', data.bus_number || 'Not Assigned');
        setText('parentBusName', data.bus_name || '--');
        setText('parentRouteName', data.route_name || '--');
        setText('parentDriverName', data.driver_name || 'Not Assigned');

        const phoneWrap = document.getElementById('parentDriverPhoneWrap');
        const phoneLink = document.getElementById('parentDriverPhoneLink');
        const phoneTxt = document.getElementById('parentDriverPhoneText');
        if (data.driver_phone && phoneWrap && phoneLink && phoneTxt) {
            phoneTxt.textContent = data.driver_phone;
            phoneLink.href = 'tel:' + data.driver_phone;
            phoneWrap.style.display = '';
        } else if (phoneWrap) {
            phoneWrap.style.display = 'none';
        }

        // Schedule change notice
        const noticeEl = document.getElementById('parentScheduleNotice');
        const noticeTxt = document.getElementById('parentScheduleNoticeText');
        if (noticeEl && noticeTxt) {
            if (data.schedule_change_notice) {
                noticeTxt.textContent = data.schedule_change_notice;
                noticeEl.style.display = 'flex';
            } else {
                noticeEl.style.display = 'none';
            }
        }

        // Unread notification badge
        if (data.unread_notifications !== undefined) {
            setText('headerUnreadBadge', String(data.unread_notifications));
            setText('tabUnreadBadge', String(data.unread_notifications));
        }

        // Child safety confirmation card
        renderSafetyBanner(data.safety);

        // Motion status pill & map
        const statusPill = document.getElementById('liveMotionPill');
        const motion = data.trip_motion_status || 'OFFLINE';
        if (statusPill) {
            if (motion === 'MOVING') {
                statusPill.textContent = 'Moving';
                statusPill.className = 'p-pill green';
            } else if (motion === 'STOPPED') {
                statusPill.textContent = 'Stopped';
                statusPill.className = 'p-pill amber';
            } else if (motion === 'GPS_UNAVAILABLE') {
                statusPill.textContent = 'GPS Unavailable';
                statusPill.className = 'p-pill red';
            } else {
                statusPill.textContent = 'Trip Not Started';
                statusPill.className = 'p-pill grey';
            }
        }

        setText('liveGpsUpdatedText', data.time_ago || (data.is_active_trip ? 'Waiting for GPS...' : 'Shift not started'));

        if (data.is_active_trip && data.has_location && data.latitude != null && data.longitude != null && !data.is_stale) {
            if (state.lastTripId !== data.active_trip_id) {
                state.lastAppliedFixMs = 0;
                state.lastTripId = data.active_trip_id;
            }
            const fixMs = Number(data.updated_at_ms || 0);
            if (fixMs === 0 || fixMs >= state.lastAppliedFixMs) {
                if (fixMs > 0) state.lastAppliedFixMs = fixMs;
                animateBusMarker(Number(data.latitude), Number(data.longitude));
                if (state.busMarker) {
                    state.busMarker.bindPopup(`
                        <strong>${escapeHtml(data.bus_number)}</strong><br>
                        Driver: ${escapeHtml(data.driver_name || '--')}<br>
                        Speed: ${data.speed != null ? data.speed : 0} km/h<br>
                        Updated: ${escapeHtml(data.time_ago || 'just now')}
                    `);
                }
            }
            setText('etaMainValue', data.pickup_eta_text || 'Arriving');
            setText('etaDistValue', data.pickup_distance_km != null ? data.pickup_distance_km + ' km remaining' : '--');
            setText('liveSpeedValue', (data.speed != null ? data.speed : 0) + ' km/h');
        } else {
            if (state.busMarker && state.map) {
                state.map.removeLayer(state.busMarker);
                state.busMarker = null;
            }
            setText('etaMainValue', data.is_active_trip ? 'GPS Unavailable' : 'Not Started');
            setText('etaDistValue', data.message || 'Waiting for live GPS update');
            setText('liveSpeedValue', '--');
        }

        // Approaching alert banner
        const arrBanner = document.getElementById('arrivalAlertBanner');
        if (arrBanner) {
            arrBanner.style.display = (data.is_arriving && data.safety && data.safety.status === 'NOT_BOARDED') ? 'flex' : 'none';
        }
    }

    async function pollLiveStatus() {
        if (!state.mapId) return;
        try {
            const res = await fetch(`/school-pu/parent/api/track-child-bus?map_id=${encodeURIComponent(state.mapId)}`, {
                headers: { 'Accept': 'application/json' },
                cache: 'no-store'
            });
            if (!res.ok) return;
            const data = await res.json();
            renderSnapshot(data);
        } catch (_) {}
    }

    async function loadSafetyHistory() {
        const tbody = document.getElementById('safetyHistoryBody');
        if (!tbody || !state.mapId) return;
        try {
            const res = await fetch(`/school-pu/parent/api/safety-history?map_id=${encodeURIComponent(state.mapId)}`, { cache: 'no-store' });
            const data = await res.json();
            if (!data || !data.success) return;
            const rows = data.history || [];
            if (rows.length === 0) {
                tbody.innerHTML = '<tr><td colspan="6" style="text-align:center;color:var(--p-muted);padding:20px;">No boarding or drop-off events recorded yet.</td></tr>';
                return;
            }
            tbody.innerHTML = rows.map(r => {
                const st = r.confirmation_status || 'UNKNOWN';
                const pill = st === 'DROPPED_OFF'
                    ? '<span class="p-pill navy">DROPPED OFF</span>'
                    : '<span class="p-pill green">BOARDED</span>';
                return `
                    <tr>
                        <td>#${escapeHtml(r.trip_id)}</td>
                        <td><strong>${escapeHtml(r.bus_number || '--')}</strong><br><small style="color:var(--p-muted);">${escapeHtml(r.route_name || '')}</small></td>
                        <td>${escapeHtml(r.boarded_at ? String(r.boarded_at).slice(0, 16) : '--')}<br><small>${escapeHtml(r.boarding_stop || '')}</small></td>
                        <td>${escapeHtml(r.dropped_off_at ? String(r.dropped_off_at).slice(0, 16) : '--')}<br><small>${escapeHtml(r.drop_stop || '')}</small></td>
                        <td>${escapeHtml(r.boarded_by_driver || r.dropped_by_driver || '--')}</td>
                        <td>${pill}</td>
                    </tr>
                `;
            }).join('');
        } catch (_) {}
    }

    async function loadNotifications() {
        const listEl = document.getElementById('notificationsFeedList');
        if (!listEl) return;
        try {
            const res = await fetch('/school-pu/parent/api/notifications', { cache: 'no-store' });
            const data = await res.json();
            if (!data || !data.success) return;
            setText('headerUnreadBadge', String(data.unread_count || 0));
            setText('tabUnreadBadge', String(data.unread_count || 0));
            const items = data.notifications || [];
            if (items.length === 0) {
                listEl.innerHTML = '<div style="padding:20px;text-align:center;color:var(--p-muted);">No notifications yet.</div>';
                return;
            }
            listEl.innerHTML = items.map(n => `
                <div class="p-notif-item ${n.is_read ? '' : 'unread'}" data-nid="${n.id}">
                    <div>
                        <div style="font-weight:800;color:var(--p-navy);font-size:0.9rem;">${escapeHtml(n.title)}</div>
                        <div style="font-size:0.84rem;color:#334155;margin-top:2px;">${escapeHtml(n.message)}</div>
                        <div style="font-size:0.74rem;color:var(--p-muted);margin-top:4px;">${escapeHtml(n.created_at ? String(n.created_at).slice(0, 16) : '')}</div>
                    </div>
                    <div>
                        ${n.is_read
                            ? '<span class="p-pill grey">Read</span>'
                            : `<button type="button" class="p-btn p-btn-outline" style="padding:4px 10px;font-size:0.75rem;" onclick="SPParent.markRead(${n.id})">Mark read</button>`}
                    </div>
                </div>
            `).join('');
        } catch (_) {}
    }

    async function markRead(id) {
        await fetch('/school-pu/parent/api/notifications/' + id + '/read', { method: 'POST' });
        await loadNotifications();
    }

    async function markAllRead() {
        await fetch('/school-pu/parent/api/notifications/read-all', { method: 'POST' });
        await loadNotifications();
    }

    async function savePreferences(e) {
        if (e) e.preventDefault();
        const payload = {
            notify_trip_started: document.getElementById('prefTripStart').checked,
            notify_approaching: document.getElementById('prefApproaching').checked,
            notify_boarding_dropoff: document.getElementById('prefSafety').checked,
            notify_delay_gps: document.getElementById('prefDelayGps').checked
        };
        const msgEl = document.getElementById('prefSavedMsg');
        try {
            const res = await fetch('/school-pu/parent/api/preferences', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify(payload)
            });
            const data = await res.json();
            if (msgEl) {
                msgEl.textContent = (data && data.success) ? 'Preferences saved.' : 'Could not save preferences.';
                msgEl.style.display = 'inline';
            }
        } catch (_) {}
    }

    function init() {
        const root = document.getElementById('parentPortalApp');
        if (!root) return;
        const mapIdRaw = root.getAttribute('data-map-id');
        state.mapId = mapIdRaw ? parseInt(mapIdRaw, 10) : null;

        document.querySelectorAll('[data-ptab]').forEach(btn => {
            btn.addEventListener('click', () => switchTab(btn.getAttribute('data-ptab')));
        });

        const prefForm = document.getElementById('parentPrefForm');
        if (prefForm) prefForm.addEventListener('submit', savePreferences);

        if (state.mapId) {
            pollLiveStatus().then(() => {});
            fetch(`/school-pu/parent/api/track-child-bus?map_id=${encodeURIComponent(state.mapId)}`, { cache: 'no-store' })
                .then(r => r.json())
                .then(snap => {
                    if (snap && snap.success) {
                        initMap(snap);
                        renderSnapshot(snap);
                    }
                })
                .catch(() => {});

            state.pollTimer = setInterval(() => {
                if (document.visibilityState === 'visible') pollLiveStatus();
            }, 3000);
        }
    }

    window.SPParent = {
        switchTab,
        markRead,
        markAllRead,
        loadNotifications,
        loadSafetyHistory
    };

    document.addEventListener('DOMContentLoaded', init);
})();
