/*
 * Workflow runs page: run toggles, copy buttons, the opt-in auto refresh and the interaction details
 * modal. The auto refresh swaps in the parts of the same page marked data-refresh-region (the run
 * list or the tool usage, and the state counts), rendered by the server. The modal's content is
 * an HTML fragment the server renders and escapes, as is the payloads' Pretty view; the raw payloads
 * are JSON and only ever set as a text value (untrusted content).
 */
document.addEventListener('DOMContentLoaded', function () {
    const page = document.getElementById('workflowRunsPage');
    if (!page) {
        return;
    }
    // The datetime-local filters are read in the browser's time zone.
    const tz = document.getElementById('filterTz');
    if (tz && !tz.value) {
        try {
            tz.value = Intl.DateTimeFormat().resolvedOptions().timeZone || '';
        } catch (e) {
            tz.value = '';
        }
    }

    // Confirmation of a form's action (the run's Cancel button); delegated, as an auto refresh
    // replaces the rows. Dismissing it sends nothing.
    page.addEventListener('submit', function (event) {
        const message = event.target.getAttribute('data-confirm');
        if (message && !window.confirm(message)) {
            event.preventDefault();
        }
    });

    // Run toggles, Expand all / Collapse all; delegated, as an auto refresh replaces the rows.
    function setExpanded(toggle, expanded) {
        const detail = document.getElementById(toggle.getAttribute('aria-controls'));
        toggle.setAttribute('aria-expanded', expanded ? 'true' : 'false');
        if (detail) {
            detail.classList.toggle('d-none', !expanded);
        }
    }

    function runToggles() {
        return page.querySelectorAll('.run-toggle');
    }

    page.addEventListener('click', function (event) {
        const toggle = event.target.closest('.run-toggle');
        if (toggle) {
            setExpanded(toggle, toggle.getAttribute('aria-expanded') !== 'true');
        }
    });
    const expandAll = document.getElementById('expandAllRuns');
    const collapseAll = document.getElementById('collapseAllRuns');
    if (expandAll) {
        expandAll.addEventListener('click', function () {
            runToggles().forEach(function (toggle) { setExpanded(toggle, true); });
        });
    }
    if (collapseAll) {
        collapseAll.addEventListener('click', function () {
            runToggles().forEach(function (toggle) { setExpanded(toggle, false); });
        });
    }

    // Copy buttons, also in the modal's inserted content
    document.addEventListener('click', function (event) {
        const button = event.target.closest('[data-copy]');
        if (button && navigator.clipboard) {
            navigator.clipboard.writeText(button.dataset.copy).catch(function () { /* not allowed */ });
        }
    });

    // A request that hangs (server gone, network down) fails after LOAD_TIMEOUT_MS. Redirects are not
    // followed: the only one here is to the login page after the session expired (with OAuth login,
    // on to the identity provider), so it fails too.
    const LOAD_TIMEOUT_MS = 30000;

    function load(url, signal) {
        const timeout = AbortSignal.timeout(LOAD_TIMEOUT_MS);
        return fetch(url, {
            signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
            redirect: 'manual'
        }).then(function (response) {
            if (response.type === 'opaqueredirect') {
                throw new Error('session expired');
            }
            if (!response.ok) {
                throw new Error('HTTP ' + response.status);
            }
            return response;
        });
    }

    // Open tool error lists, keyed by table and tool: a row's id is its position, which shifts when
    // the tools are ordered differently after a reload.
    function openToolErrors(root) {
        return new Set(Array.from(root.querySelectorAll('[data-tool-errors].show'))
            .map(function (row) { return row.dataset.toolErrors; }));
    }

    function restoreToolErrors(root, open) {
        root.querySelectorAll('[data-tool-errors]').forEach(function (row) {
            if (open.has(row.dataset.toolErrors)) {
                row.classList.add('show');
                root.querySelectorAll('[aria-controls="' + row.id + '"]').forEach(function (toggle) {
                    toggle.classList.remove('collapsed');
                    toggle.setAttribute('aria-expanded', 'true');
                });
            }
        });
    }

    // A run's Tools view: an HTML fragment rendered (and escaped) by the server, loaded when first
    // shown. The auto refresh loads it again in place, so what it shows stays until the update arrives.
    function loadTools(pane) {
        pane.dataset.loaded = 'true';
        return load(pane.dataset.toolsUrl)
            .then(function (response) { return response.text(); })
            .then(function (html) {
                const open = openToolErrors(pane);
                pane.innerHTML = html;
                formatLocale(pane);
                restoreToolErrors(pane, open);
            });
    }

    page.addEventListener('show.bs.tab', function (event) {
        const pane = document.querySelector(event.target.dataset.bsTarget);
        if (!pane || !pane.dataset.toolsUrl || pane.dataset.loaded) {
            return;
        }
        loadTools(pane).catch(function () {
            // Let a later click try again.
            delete pane.dataset.loaded;
            pane.firstElementChild.textContent = pane.dataset.failed;
        });
    });

    // Interaction details modal: its content is an HTML fragment rendered (and escaped) by the server.
    const modal = document.getElementById('interactionModal');
    if (modal) {
        const dialog = modal.querySelector('.modal-dialog');
        const placeholder = dialog.innerHTML;
        // The JSON editors created for the payloads, released when the modal's content is replaced.
        const views = [];
        let pending = null;
        // The Details button whose interaction is shown.
        let opener = null;
        function destroyViews() {
            views.splice(0).forEach(function (view) {
                if (view) {
                    view.destroy();
                }
            });
        }
        modal.addEventListener('show.bs.modal', function (event) {
            const url = event.relatedTarget && event.relatedTarget.dataset.interactionUrl;
            if (pending) {
                pending.abort();
            }
            destroyViews();
            dialog.innerHTML = placeholder;
            if (!url) {
                return;
            }
        // The Details buttons of the opener's rounds table; none for the links in the tool tables.
        function roundButtons() {
            const rounds = opener && opener.closest('[data-rounds]');
            return rounds ? Array.from(rounds.querySelectorAll('[data-interaction-url]')) : [];
        }

        // The Details button of the previous (-1) or next (1) row, if there is one.
        function neighbour(step) {
            const buttons = roundButtons();
            return buttons[buttons.indexOf(opener) + step];
        }

        function updateNavigation() {
            dialog.querySelector('[data-round-navigation]')
                .classList.toggle('d-none', roundButtons().length === 0);
            dialog.querySelectorAll('[data-round-step]').forEach(function (button) {
                button.disabled = !neighbour(Number(button.dataset.roundStep));
            });
        }

        // Replaces the dialog's content. A focus inside it moves to the modal, so that it is not lost,
        // and on to the same previous/next button unless that is now disabled.
        function setContent(html) {
            const hadFocus = dialog.contains(document.activeElement);
            const step = hadFocus && document.activeElement.dataset.roundStep;
            dialog.innerHTML = html;
            updateNavigation();
            if (hadFocus) {
                modal.focus();
                const button = step && dialog.querySelector('[data-round-step="' + step + '"]');
                if (button) {
                    button.focus();
                }
            }
        }

        // What the dialog shows stays until the response arrives.
        function loadDetails() {
            if (pending) {
                pending.abort();
            }
            pending = new AbortController();
            load(opener.dataset.interactionUrl, pending.signal)
                .then(function (response) { return response.text(); })
                .then(function (html) {
                    setContent(html);
                    formatLocale(dialog);
                })
                .catch(function (error) {
                    if (error.name !== 'AbortError') {
                        setContent(placeholder);
                        dialog.querySelector('.modal-title').textContent = modal.dataset.failed;
                    }
                });
        }

        function showNeighbour(step) {
            const button = neighbour(step);
            if (button) {
                opener = button;
                loadDetails();
            }
        }

        modal.addEventListener('show.bs.modal', function (event) {
            opener = event.relatedTarget;
            setContent(placeholder);
            if (opener && opener.dataset.interactionUrl) {
                loadDetails();
            }
        });
        modal.addEventListener('click', function (event) {
            const button = event.target.closest('[data-round-step]');
            if (button) {
                showNeighbour(Number(button.dataset.roundStep));
            }
        });
        // On the document: not every browser leaves the focus in the dialog after a mouse click.
        document.addEventListener('keydown', function (event) {
            if (!modal.classList.contains('show')) {
                return;
            }
            // One request per key press, also while the key is held down.
            if (event.repeat || event.ctrlKey || event.altKey || event.metaKey) {
                return;
            }
            const key = event.key.toLowerCase();
            if (key === 'w') {
                showNeighbour(-1);
            } else if (key === 's') {
                showNeighbour(1);
            }
        });
        modal.addEventListener('hidden.bs.modal', function () {
            if (pending) {
                pending.abort();
                pending = null;
            }
            destroyViews();
            opener = null;
            dialog.innerHTML = placeholder;
        });
        // Payloads: the Pretty view (an escaped server fragment) is loaded the first time the section
        // opens, the JSON view the first time it is chosen.
        modal.addEventListener('show.bs.collapse', function (event) {
            const section = event.target;
            if (section.id !== 'interactionRaw' || section.dataset.loaded) {
                return;
            }
            section.dataset.loaded = 'true';
            const pretty = section.querySelector('[data-payload-view="pretty"]');
            load(section.dataset.prettyUrl)
                .then(function (response) { return response.text(); })
                .then(function (html) { pretty.innerHTML = html; })
                .catch(function () { pretty.firstElementChild.textContent = section.dataset.failed; });
        });
        modal.addEventListener('change', function (event) {
            if (event.target.name !== 'payloadView') {
                return;
            }
            const section = event.target.closest('#interactionRaw');
            const json = event.target.value === 'json';
            section.querySelector('[data-payload-view="pretty"]').classList.toggle('d-none', json);
            section.querySelector('[data-payload-view="json"]').classList.toggle('d-none', !json);
            if (json && !section.dataset.jsonLoaded) {
                section.dataset.jsonLoaded = 'true';
                loadJson(section);
            }
        });

        // The stored text, indented when it parses (a payload cut at the length limit does not), in
        // read-only JSON editors; the plain read-only text areas stay when the editor cannot load.
        function indented(text) {
            try {
                return JSON.stringify(JSON.parse(text), null, 2);
            } catch (e) {
                return text;
            }
        }

        function loadJson(section) {
            const fields = section.querySelectorAll('[data-raw]');
            fields.forEach(function (el) { el.value = section.dataset.loading; });
            load(section.dataset.rawUrl)
                .then(function (response) { return response.json(); })
                .then(function (payload) {
                    fields.forEach(function (el) {
                        const value = payload[el.dataset.raw];
                        el.value = value != null ? indented(value) : '—';
                        const copy = section.querySelector('[data-raw-copy="' + el.dataset.raw + '"]');
                        if (copy && value != null) {
                            copy.dataset.copy = value;
                            copy.disabled = false;
                        }
                    });
                    return import(section.dataset.jsonEditorUrl).then(function (editor) {
                        if (!section.isConnected) {
                            return; // the modal was closed while the payloads were loading
                        }
                        fields.forEach(function (el) {
                            views.push(editor.initJsonEditor(el, { readOnly: true, minHeight: '80px', maxHeight: '420px' }));
                        });
                    }).catch(function () { /* the text areas show the payloads */ });
                })
                .catch(function () {
                    fields.forEach(function (el) { el.value = section.dataset.failed; });
                });
        }
    }
    // Auto refresh (opt-in): reloads the page's refresh regions in place every few seconds, keeping
    // the filters, the page, the expanded runs and the open tool error lists. The interval select's
    // first entry, 0, is off; the browser keeps the choice, shared by both tabs.
    const refreshInterval = document.getElementById('autoRefreshInterval');
    const refreshFailed = document.getElementById('autoRefreshFailed');
    if (refreshInterval) {
        const storageKey = 'workflowRuns.autoRefresh';
        const regions = Array.from(page.querySelectorAll('[data-refresh-region]'))
            .map(function (region) { return region.id; });
        let timer = null;
        let refreshing = false;

        function seconds() {
            return Number(refreshInterval.value);
        }

        try {
            const stored = String(Number(localStorage.getItem(storageKey)));
            if (refreshInterval.querySelector('option[value="' + stored + '"]')) {
                refreshInterval.value = stored;
            }
        } catch (e) {
            // Storage unavailable: keep the default (off).
        }

        function schedule() {
            clearTimeout(timer);
            timer = seconds() > 0 ? setTimeout(tick, seconds() * 1000) : null;
        }

        // Not while a details dialog is open, or while a select or field in what would be replaced is
        // in use or a keyboard user's focus is there. The focus a mouse click leaves on a button does
        // not count: it would pause the refresh until the user clicks elsewhere.
        function canRefresh() {
            const active = document.activeElement;
            const inRegion = active && active.closest('[data-refresh-region]');
            return !refreshing && !(modal && modal.classList.contains('show'))
                && !(inRegion && active.matches('select, input, :focus-visible'));
        }

        function tick() {
            if (document.hidden) {
                return; // resumed by visibilitychange
            }
            if (!canRefresh()) {
                schedule();
                return;
            }
            refreshing = true;
            load(window.location.href)
                .then(function (response) { return response.text(); })
                .then(function (html) {
                    const fresh = new DOMParser().parseFromString(html, 'text/html');
                    if (!regions.every(function (id) { return fresh.getElementById(id); })) {
                        throw new Error('unexpected page');
                    }
                    const expanded = new Set(Array.from(page.querySelectorAll('.run-toggle[aria-expanded="true"]'))
                        .map(function (toggle) { return toggle.getAttribute('aria-controls'); }));
                    const openErrors = openToolErrors(page);
                    // A run's active tab (Rounds or Tools) is shown again. A Tools view on screen is
                    // moved across as it is, then loaded again in place.
                    const activeTabs = Array.from(page.querySelectorAll('[data-bs-toggle="pill"].active'))
                        .map(function (tab) { return tab.dataset.bsTarget; });
                    const shownTools = Array.from(page.querySelectorAll('[data-tools-url].active[data-loaded]'));
                    regions.forEach(function (id) {
                        const region = fresh.getElementById(id);
                        document.getElementById(id).replaceWith(region);
                        formatLocale(region);
                    });
                    runToggles().forEach(function (toggle) {
                        setExpanded(toggle, expanded.has(toggle.getAttribute('aria-controls')));
                    });
                    shownTools.forEach(function (pane) {
                        const replacement = document.getElementById(pane.id);
                        if (replacement) {
                            replacement.replaceWith(pane);
                        }
                    });
                    activeTabs.forEach(function (target) {
                        const tab = page.querySelector('[data-bs-toggle="pill"][data-bs-target="' + target + '"]');
                        if (tab && !tab.classList.contains('active')) {
                            bootstrap.Tab.getOrCreateInstance(tab).show();
                        }
                    });
                    restoreToolErrors(page, openErrors);
                    refreshFailed.classList.add('d-none');
                    // The next refresh waits for these.
                    return Promise.all(shownTools.filter(function (pane) { return pane.isConnected; })
                        .map(function (pane) {
                            return loadTools(pane).catch(function () {
                                // Keeps what it showed; the next refresh tries again.
                            });
                        }));
                })
                .catch(function () {
                    refreshFailed.classList.remove('d-none');
                })
                .finally(function () {
                    refreshing = false;
                    schedule();
                });
        }

        schedule();
        refreshInterval.addEventListener('change', function () {
            try {
                localStorage.setItem(storageKey, refreshInterval.value);
            } catch (e) {
                // Storage unavailable: the choice lasts until the page is left.
            }
            refreshFailed.classList.add('d-none');
            schedule();
        });
        // Back on a tab that was hidden: show the current state right away.
        document.addEventListener('visibilitychange', function () {
            if (!document.hidden && seconds() > 0) {
                clearTimeout(timer);
                tick();
            }
        });
    }
});
