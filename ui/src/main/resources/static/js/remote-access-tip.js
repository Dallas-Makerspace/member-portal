// "You don't need the jump server to add members to groups" tip on the Remote Access page.
// Runs right after the tip's markup so a dismissed tip never flashes. Events go out as
// feature_usage under remote_access_tip: view (shown), cta_click, dismiss.
(function () {
    'use strict';
    var KEY = 'dms.remoteAccessTip.groups.dismissed';
    var tip = document.getElementById('ra-groups-tip');
    if (!tip) return;

    function dismissed() {
        try { return localStorage.getItem(KEY) === '1'; } catch (e) { return false; }
    }
    function track(action) {
        if (typeof window.trackFeature === 'function') window.trackFeature('remote_access_tip', action, 'completed');
    }

    if (dismissed()) return;
    tip.hidden = false;

    // action-tracker.js loads after this script, so the first view event waits for it.
    document.addEventListener('DOMContentLoaded', function () { track('view'); });

    tip.addEventListener('click', function (e) {
        if (e.target.closest('[data-tip-cta]')) {
            track('cta_click');
        } else if (e.target.closest('[data-tip-dismiss]')) {
            track('dismiss');
            try { localStorage.setItem(KEY, '1'); } catch (err) { /* private mode: it just returns next visit */ }
            tip.hidden = true;
        }
    });
})();
