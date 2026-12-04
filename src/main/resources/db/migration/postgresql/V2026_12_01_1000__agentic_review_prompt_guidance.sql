-- ---------------------------------------------------------------------------------------------
-- Move the review's content guidance into the operator-editable role description
--
-- The built-in parts of the agentic-review prompt (the native tool protocol, the review tool
-- descriptions and the legacy protocol rules) used to prescribe how long and how detailed the
-- review is: a multi-paragraph assessment, code quotes in explanations, code blocks in every
-- recommendation, a list of what counts as MEDIUM or LOW, and a mandatory coverage section. An
-- operator could not override that from the role description. Those built-in texts are now
-- neutral and defer to the role description, so the guidance moves here: a seeded role
-- description keeps producing the same reviews as before.
--
-- Only rows that still carry the seeded sentence from V2026_11_17_1000 are touched: an
-- operator-customised role description is their decision, and it now really governs the output.
-- The sentence is on one line of the seeded text, so the line endings the seed was stored with
-- do not matter.
-- ---------------------------------------------------------------------------------------------

UPDATE system_prompts
SET review_agent_system_prompt = REPLACE(
        review_agent_system_prompt,
        'Put the substance into the fields: a detailed overall assessment of the change, and for '
        || 'each finding the reasoning, the impact and a concrete recommendation, with a code '
        || 'snippet whenever the fix is code.',
        'Put the substance into the fields:' || CHR(10)
        || '  * Overall assessment: judge the change as a whole, for a reader who has not opened '
        || 'the code: what it does, how sound the approach and implementation are, the main '
        || 'risks, and what is done well. Scale the depth to the change: several paragraphs or a '
        || 'short list where the change warrants it; a trivial change can be judged briefly, but '
        || 'do not reduce a substantial change to one sentence.' || CHR(10)
        || '  * Each finding: the reasoning behind it, quoting the relevant code in a fenced block '
        || 'when that makes the problem clearer; the impact; and a concrete recommendation. When '
        || 'the fix is code, show it in a short fenced block with a language tag (the changed '
        || 'lines, not the whole file).' || CHR(10)
        || '  * Severity: BLOCKER for what must be fixed before merging (bug, security hole, '
        || 'broken test, missing error handling, anything that could cause a production defect); '
        || 'MEDIUM for what should be addressed but need not block on its own (code quality, '
        || 'unclear naming, missing edge-case tests, maintainability risk); LOW for minor, '
        || 'stylistic or optional points.' || CHR(10)
        || '  * Coverage: always state what you inspected (files, callers, tests) and what you did '
        || 'not or could not verify.')
WHERE review_agent_system_prompt LIKE '%Put the substance into the fields: a detailed overall assessment of the change%';
