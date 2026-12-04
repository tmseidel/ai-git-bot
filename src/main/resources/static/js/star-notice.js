/*
 * GitHub star notice on the dashboard: a small balloon above the "Recent workflow runs" card.
 * The server renders it (hidden) only while few workflow runs succeeded; this script shows it once
 * per browser and writes the "already shown" cookie as soon as it appears. While the first-visit
 * tour (balloon-help.js) is due, the notice waits for a later visit.
 */
document.addEventListener('DOMContentLoaded', function () {
    var COOKIE_NAME = 'giteabot_star_notice';
    var TOUR_COOKIE_NAME = 'giteabot_tour_version';
    var COOKIE_MAX_AGE_SECONDS = 60 * 60 * 24 * 365 * 10; // 10 years

    var notice = document.getElementById('starNotice');
    if (!notice) {
        return;
    }

    function getCookie(name) {
        var prefix = name + '=';
        var parts = document.cookie ? document.cookie.split(';') : [];
        for (var i = 0; i < parts.length; i++) {
            var part = parts[i].trim();
            if (part.indexOf(prefix) === 0) {
                return decodeURIComponent(part.substring(prefix.length));
            }
        }
        return null;
    }

    if (getCookie(COOKIE_NAME) !== null) {
        return;
    }
    if (getCookie(TOUR_COOKIE_NAME) !== (window.giteabotTourVersion || 'dev')) {
        return;
    }

    notice.classList.remove('d-none');
    document.cookie = COOKIE_NAME + '=shown; path=/; max-age=' + COOKIE_MAX_AGE_SECONDS + '; samesite=lax';

    function close() {
        notice.remove();
    }
    notice.querySelector('[data-star-notice-close]').addEventListener('click', close);
    notice.querySelector('[data-star-notice-link]').addEventListener('click', close);
});
