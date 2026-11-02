#!/usr/bin/env node
/**
 * Copies the desktop app's prompts, word for word, into the Android app's assets, so answers
 * keep the same format as desktop. Run it after a desktop prompt changes:
 *
 *   node tools/sync-desktop-prompts.js [path to the desktop repo]       writes the assets
 *   node tools/sync-desktop-prompts.js [path] --check                   fails if they differ
 *
 * The assets are committed, so building the Android app does not need the desktop repo.
 */
const fs = require('fs');
const path = require('path');

const args = process.argv.slice(2);
const check = args.includes('--check');
const desktop = path.resolve(args.find(a => !a.startsWith('--')) || path.join(__dirname, '..', '..'));
const assets = path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'desktop');

const read = (file) => fs.readFileSync(path.join(desktop, file), 'utf8');

// Evaluates a JS template literal found after `marker`, exactly as Node would read it
function template(file, marker, vars = {}) {
    const source = read(file);
    const at = source.indexOf(marker);
    if (at < 0) throw new Error(`${marker} not found in ${file}`);
    const start = source.indexOf('`', at);
    let end = start + 1;
    while (source[end] !== '`') end += source[end] === '\\' ? 2 : 1;
    const literal = source.slice(start, end + 1);
    return new Function(...Object.keys(vars), `return ${literal};`)(...Object.values(vars));
}

const outputs = {
    'system_prompt.md': template('src/lib/llm/systemPrompt.js', 'GEMINI_SYSTEM_PROMPT ='),
    'vision_instruction.md': template('src/lib/llm/ModelRouter.js', 'const VISION_INSTRUCTION ='),
    'search_decision.md': template('src/lib/llm/ModelRouter.js', 'const SEARCH_DECISION_PROMPT ='),
    'web_notes.md': template('src/lib/llm/ModelRouter.js', 'const WEB_NOTES_PROMPT ='),
    'session_analysis.md': template('src/services/session-transcript.service.js', 'const SESSION_ANALYSIS_PROMPT ='),
    'resume_block.md': template('src/lib/llm/resumeContext.js', 'function buildResumeBlock', { resume: '{{RESUME}}' })
};
for (const file of fs.readdirSync(path.join(desktop, 'prompts'))) {
    if (file.endsWith('.md')) outputs[`skills/${file}`] = read(`prompts/${file}`);
}

let different = 0;
for (const [name, text] of Object.entries(outputs)) {
    const target = path.join(assets, name);
    if (check) {
        if (!fs.existsSync(target) || fs.readFileSync(target, 'utf8') !== text) {
            console.log(`differs: ${name}`);
            different++;
        }
    } else {
        fs.mkdirSync(path.dirname(target), { recursive: true });
        fs.writeFileSync(target, text);
    }
}
console.log(check ? `${Object.keys(outputs).length} checked, ${different} differ` : `${Object.keys(outputs).length} written`);
process.exit(different ? 1 : 0);
