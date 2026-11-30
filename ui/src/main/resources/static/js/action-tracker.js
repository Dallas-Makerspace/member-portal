/**
 * User Action Tracker
 * Logs external link clicks and button actions to Elasticsearch, plus
 * structured feature_usage events (D7) for v1 features - ES-only, never
 * bridged to PostHog (D4).
 */
(function() {
    'use strict';

    const TRACK_ENDPOINT = '/api/track';
    // Short links have their own server-side click tracking (short_link_clicks table), so
    // '/go/*' is excluded here to avoid a redundant, less-detailed tracking path.
    const EXCLUDED_PATHS = ['/go/'];

    // v1 feature_usage allow-lists (D2/D7), mirroring ActionTrackingHandler.
    // The server re-validates and rejects anything outside these with 400.
    const FEATURES = ['profile', 'groups', 'committees', 'search', 'interlock_tools', 'interlock_cabinets', 'bambu_printers', 'short_links', 'suggested_events', 'suggested_courses', 'notifications', 'settings'];
    const FEATURE_ACTIONS = ['view', 'edit_start', 'edit_submit', 'search', 'follow', 'unfollow', 'message', 'print_watch', 'copy', 'create', 'join', 'leave'];
    const FEATURE_OUTCOMES = ['started', 'completed', 'failed', 'abandoned'];

    // URI path -> v1 feature, mirroring docs/features/feature-usage-logging/queries.md (D5).
    // Order matters: more specific paths first. Returns null for unmapped pages.
    function featureForPath(path) {
        if (path === '/profile-me') return 'profile';
        if (path.indexOf('/profile/') === 0) {
            if (path.slice(-'/notifications'.length) === '/notifications') return 'notifications';
            return path.slice(-'/settings'.length) === '/settings' ? 'settings' : 'profile';
        }
        if (path === '/committees/3d-fab/printers' || path.indexOf('/bambu-api/') === 0) return 'bambu_printers';
        if (path.indexOf('/committees/') === 0) return 'committees';
        if (path.indexOf('/groups/') === 0) return 'groups';
        if (path === '/search' || path === '/search-preload') return 'search';
        if (path === '/interlock-tools' || path.indexOf('/interlock-tools/') === 0) return 'interlock_tools';
        if (path === '/interlock-cabinets' || path.indexOf('/interlock-cabinets/') === 0) return 'interlock_cabinets';
        if (path.indexOf('/short-links/') === 0) return 'short_links';
        return null;
    }

    /**
     * Emit a structured feature_usage event (D7): feature/action/outcome from the
     * v1 allow-lists, entry_point is the current path. Invalid values are dropped
     * here; the server validates again. ES-only - never bridged to PostHog (D4).
     */
    function trackFeature(feature, action, outcome, extra) {
        if (FEATURES.indexOf(feature) === -1 ||
            FEATURE_ACTIONS.indexOf(action) === -1 ||
            FEATURE_OUTCOMES.indexOf(outcome) === -1) {
            return;
        }
        var details = {
            feature: feature,
            action: action,
            outcome: outcome,
            entry_point: window.location.pathname
        };
        if (extra && typeof extra.duration_ms === 'number' && extra.duration_ms >= 0) {
            details.duration_ms = Math.floor(extra.duration_ms);
        }
        track('feature_usage', details);
    }

    // Expose for page scripts (edit forms, search submit, etc.)
    window.trackFeature = trackFeature;

    /**
     * Click handler for [data-track-feature] elements. Attributes:
     * data-track-feature (required, v1 feature name),
     * data-track-feature-action (default 'view'),
     * data-track-feature-outcome (default 'started').
     */
    function trackFeatureClick(element) {
        var feature = element.getAttribute('data-track-feature');
        var action = element.getAttribute('data-track-feature-action') || 'view';
        var outcome = element.getAttribute('data-track-feature-outcome') || 'started';
        trackFeature(feature, action, outcome);
    }

    /**
     * Check if current page should be excluded from tracking
     */
    function isExcludedPage() {
        const path = window.location.pathname;
        return EXCLUDED_PATHS.some(excluded => path.startsWith(excluded));
    }

    /**
     * Send tracking data to server (non-blocking)
     */
    function track(actionType, actionDetails) {
        const payload = JSON.stringify({
            actionType: actionType,
            ...actionDetails,
            uri: window.location.pathname
        });

        if (navigator.sendBeacon) {
            const blob = new Blob([payload], { type: 'application/json' });
            navigator.sendBeacon(TRACK_ENDPOINT, blob);
        } else {
            fetch(TRACK_ENDPOINT, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: payload,
                keepalive: true
            }).catch(function() {});
        }

        // Bridge to PostHog — except feature_usage events, which are ES-only (D4):
        // they must never leave the portal's own Elasticsearch pipeline.
        if (actionType !== 'feature_usage' && window.posthog && typeof window.posthog.capture === 'function') {
            window.posthog.capture(actionType, actionDetails || {});
        }
    }

    // Expose track function globally for PWA and other tracking
    window.track = track;

    /**
     * Track external link click
     */
    function trackExternalLink(element) {
        var href = element.getAttribute('href') || '';
        var linkText = (element.textContent || '').trim().substring(0, 100);

        track('external_link_click', {
            destinationUrl: href,
            linkText: linkText
        });
    }

    /**
     * Track button action
     */
    function trackButtonAction(element) {
        var actionName = element.getAttribute('data-track-action') ||
                        (element.textContent || '').trim().substring(0, 50) ||
                        'unknown';
        var actionCategory = element.getAttribute('data-track-category') || 'button';
        var actionLabel = element.getAttribute('data-track-label') || '';

        var actionDetails = {
            actionName: actionName,
            actionCategory: actionCategory
        };

        if (actionLabel) {
            actionDetails.actionLabel = actionLabel;
        }

        track('button_action', actionDetails);
    }

    /**
     * Initialize click tracking
     */
    function init() {
        if (isExcludedPage()) {
            return;
        }

        // Page-view emission (D7): one view/started event per v1 feature page.
        var feature = featureForPath(window.location.pathname);
        if (feature) {
            trackFeature(feature, 'view', 'started');
        }

        document.addEventListener('click', function(event) {
            var target = event.target.closest('a[target="_blank"], [data-track-action], [data-track-feature]');
            if (!target) return;

            if (target.tagName === 'A' && target.getAttribute('target') === '_blank') {
                trackExternalLink(target);
            }

            if (target.hasAttribute('data-track-action')) {
                trackButtonAction(target);
            }

            if (target.hasAttribute('data-track-feature')) {
                trackFeatureClick(target);
            }
        }, { capture: true });
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        init();
    }
})();
