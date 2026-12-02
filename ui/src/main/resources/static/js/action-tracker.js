/**
 * User Action Tracker
 * Logs external link clicks and button actions to Elasticsearch, plus
 * feature_usage events (docs/features/feature-usage-logging), which are never sent to PostHog.
 */
(function() {
    'use strict';

    const TRACK_ENDPOINT = '/api/track';
    // Short links have their own server-side click tracking (short_link_clicks table), so
    // '/go/*' is excluded here to avoid a redundant, less-detailed tracking path.
    const EXCLUDED_PATHS = ['/go/'];

    // feature_usage allow-lists, mirroring FeatureUsageLogger; the server validates again.
    const FEATURES = ['profile', 'groups', 'committees', 'search', 'interlock_tools', 'interlock_cabinets', 'bambu_printers', 'short_links', 'suggested_events', 'suggested_courses', 'notifications', 'settings', 'remote_access_tip'];
    const FEATURE_ACTIONS = ['view', 'edit_start', 'edit_submit', 'search', 'follow', 'unfollow', 'message', 'print_watch', 'print_unwatch', 'copy', 'create', 'join', 'leave', 'cta_click', 'dismiss'];
    const FEATURE_OUTCOMES = ['started', 'completed', 'failed', 'abandoned'];

    // Member-facing pages only; admin, debug and API paths are left out.
    const PAGE_FEATURES = [
        [/^\/profile-me$/, 'profile'],
        [/^\/profile\/@[^/]+$/, 'profile'],
        [/^\/profile\/@[^/]+\/settings$/, 'settings'],
        [/^\/profile\/@[^/]+\/notifications$/, 'notifications'],
        [/^\/committees\/3d-fab\/printers$/, 'bambu_printers'],
        [/^\/committees(\/[^/]+(\/followers)?)?$/, 'committees'],
        [/^\/groups(\/[^/]+)?$/, 'groups'],
        [/^\/search$/, 'search'],
        [/^\/interlock-tools$/, 'interlock_tools'],
        [/^\/interlock-cabinets$/, 'interlock_cabinets'],
        [/^\/short-links(\/\d+)?$/, 'short_links']
    ];

    function featureForPath(path) {
        for (var i = 0; i < PAGE_FEATURES.length; i++) {
            if (PAGE_FEATURES[i][0].test(path)) return PAGE_FEATURES[i][1];
        }
        return null;
    }

    /** Sends a feature_usage event (Elasticsearch only, never PostHog). Invalid values are dropped. */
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
        if (extra && /^(http_[1-5]\d\d|network)$/.test(extra.reason)) {
            details.reason = extra.reason;
        }
        track('feature_usage', details);
    }

    /** Sends 'started' now; finish(outcome) sends the one terminal event with its duration. */
    function startFeatureFlow(feature, action) {
        var startedAt = Date.now();
        var finished = false;
        trackFeature(feature, action, 'started');
        return {
            finish: function(outcome) {
                if (finished) return;
                finished = true;
                trackFeature(feature, action, outcome, { duration_ms: Date.now() - startedAt });
            }
        };
    }

    window.trackFeature = trackFeature;
    window.startFeatureFlow = startFeatureFlow;

    /** One-shot click events: data-track-feature, data-track-feature-action (default 'view'). */
    function trackFeatureClick(element) {
        var feature = element.getAttribute('data-track-feature');
        var action = element.getAttribute('data-track-feature-action') || 'view';
        trackFeature(feature, action, 'completed');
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

        // Bridge to PostHog, except feature_usage events, which stay in Elasticsearch.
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

        var feature = featureForPath(window.location.pathname);
        if (feature) {
            trackFeature(feature, 'view', 'completed');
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
