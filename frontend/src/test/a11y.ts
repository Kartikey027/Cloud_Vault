import axe from 'axe-core';

/**
 * Runs the axe-core rules over the whole page the app has rendered and returns one line per
 * violation, so a failing assertion names the rule and the element it was raised for.
 *
 * <p>jsdom has no layout and no painting, so the rules that need either cannot be judged here and
 * are switched off; the end-to-end accessibility test runs the full rule set in a real browser.
 */
export async function accessibilityProblems(): Promise<string[]> {
  // index.html declares the language; jsdom starts from a bare document.
  document.documentElement.lang = 'en';
  const results = await axe.run(document, {
    rules: {
      'color-contrast': { enabled: false },
      'target-size': { enabled: false },
    },
  });
  return results.violations.map((violation) => {
    const where = violation.nodes.map((node) => node.target.join(' ')).join(', ');
    return `${violation.id} (${violation.impact ?? 'unknown'}): ${violation.help} — ${where}`;
  });
}
