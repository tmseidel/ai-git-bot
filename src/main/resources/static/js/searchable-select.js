/**
 * Searchable dropdowns: every `<select data-searchable>` becomes a Tom Select
 * (https://tom-select.js.org/), so its options can be filtered by typing in a search box at the
 * top of the open dropdown. The original `<select>` stays in the form and keeps the chosen value.
 * Without Tom Select (e.g. the CDN is blocked) the plain select remains.
 *
 * Loaded by the `fragments/searchable-select :: assets` fragment, which also sets
 * `window.giteabotSelectTexts` ({search, noMatches}).
 */
document.addEventListener('DOMContentLoaded', function () {
    'use strict';
    if (typeof TomSelect === 'undefined') {
        return;
    }
    const texts = window.giteabotSelectTexts;
    document.querySelectorAll('select[data-searchable]').forEach(function (select) {
        new TomSelect(select, {
            // The search box sits in the dropdown, so the field keeps its height.
            plugins: ['dropdown_input'],
            placeholder: texts.search,
            // Show every option, not only the first 50.
            maxOptions: null,
            // Keep "All repositories" / "All bots" (value "") selectable.
            allowEmptyOption: true,
            render: {
                // The selection is cut off when too long; the tooltip shows all of it.
                item: function (data, escape) {
                    return '<div class="text-truncate" title="' + escape(data.text) + '">' + escape(data.text) + '</div>';
                },
                no_results: function (data, escape) {
                    return '<div class="no-results">' + escape(texts.noMatches) + '</div>';
                }
            }
        });
    });
});
