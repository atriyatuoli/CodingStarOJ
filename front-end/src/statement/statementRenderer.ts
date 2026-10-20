import { marked } from 'marked';
import DOMPurify from 'dompurify';
import katex from 'katex';
import 'katex/dist/katex.min.css';
import type { ProblemStatementFormat } from '../types';

marked.setOptions({
  gfm: true,
  breaks: true,
  async: false
});

const MARKDOWN_SANITIZE_CONFIG = {
  USE_PROFILES: { html: true, mathMl: true, svg: true },
  ADD_ATTR: ['target', 'rel', 'class']
};

// Raw statement HTML is sanitized before KaTeX output is injected. The second pass permits
// KaTeX's trusted inline layout styles without allowing a teacher-authored style attribute through.
const KATEX_SANITIZE_CONFIG = {
  USE_PROFILES: { html: true, mathMl: true, svg: true },
  ADD_ATTR: ['target', 'rel', 'class', 'style']
};

const TOKEN_PREFIX = 'CODINGSTAR_MATH_';

function escapeHtml(value: string) {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#039;');
}

function stashMath(source: string) {
  const formulas: Array<{ token: string; value: string; displayMode: boolean }> = [];
  let index = 0;
  const add = (value: string, displayMode: boolean) => {
    const token = `${TOKEN_PREFIX}${index++}END`;
    formulas.push({ token, value, displayMode });
    return token;
  };

  // Protect fenced and inline code before looking for dollar-delimited formulas.
  const codeBlocks: string[] = [];
  let protectedSource = source.replace(/```[\s\S]*?```/g, (block) => {
    const token = `${TOKEN_PREFIX}CODE_${codeBlocks.length}END`;
    codeBlocks.push(block);
    return token;
  });
  protectedSource = protectedSource.replace(/`[^`\n]+`/g, (inline) => {
    const token = `${TOKEN_PREFIX}INLINE_${codeBlocks.length}END`;
    codeBlocks.push(inline);
    return token;
  });

  protectedSource = protectedSource
    .replace(/\$\$([\s\S]*?)\$\$/g, (_, value: string) => add(value.trim(), true))
    .replace(/\\\[([\s\S]*?)\\\]/g, (_, value: string) => add(value.trim(), true))
    .replace(/\\\(([\s\S]*?)\\\)/g, (_, value: string) => add(value.trim(), false))
    .replace(/(?<!\\)\$([^$\n]+?)\$/g, (_, value: string) => add(value.trim(), false));

  protectedSource = protectedSource.replace(new RegExp(`${TOKEN_PREFIX}CODE_(\\d+)END`, 'g'), (_, value: string) => codeBlocks[Number(value)]);
  protectedSource = protectedSource.replace(new RegExp(`${TOKEN_PREFIX}INLINE_(\\d+)END`, 'g'), (_, value: string) => codeBlocks[Number(value)]);
  return { source: protectedSource, formulas };
}

function renderMath(value: string, displayMode: boolean) {
  try {
    return katex.renderToString(value, {
      displayMode,
      throwOnError: false,
      strict: 'ignore',
      output: 'htmlAndMathml'
    });
  } catch {
    return `<code class="statement-math-error">${escapeHtml(value)}</code>`;
  }
}

function renderMarkdown(source: string) {
  const { source: prepared, formulas } = stashMath(source);
  let html = String(marked.parse(prepared));
  html = DOMPurify.sanitize(html, MARKDOWN_SANITIZE_CONFIG);
  for (const formula of formulas) {
    html = html.split(formula.token).join(renderMath(formula.value, formula.displayMode));
  }
  return DOMPurify.sanitize(html, KATEX_SANITIZE_CONFIG);
}

function latexToMarkdown(source: string) {
  let value = source.replace(/\r\n?/g, '\n');
  value = value
    .replace(/\\begin\{equation\*?\}([\s\S]*?)\\end\{equation\*?\}/gi, (_, body: string) => `\n\n$$${body.trim()}$$\n\n`)
    .replace(/\\begin\{align\*?\}([\s\S]*?)\\end\{align\*?\}/gi, (_, body: string) => `\n\n$$\\begin{aligned}${body}\\end{aligned}$$\n\n`);

  const codeBlocks: string[] = [];
  value = value.replace(
    /\\begin\{(?:verbatim|lstlisting|minted)\}(?:\[[^\]]*\]|\{[^}]*\})?([\s\S]*?)\\end\{(?:verbatim|lstlisting|minted)\}/gi,
    (_, body: string) => {
      const token = `${TOKEN_PREFIX}LATEX_CODE_${codeBlocks.length}END`;
      codeBlocks.push(body.replace(/^\s*\n|\n\s*$/g, ''));
      return `\n\n${token}\n\n`;
    }
  );

  const protectedMath = stashMath(value);
  value = protectedMath.source
    .replace(/\\documentclass(?:\[[^\]]*\])?\{[^}]*\}/g, '')
    .replace(/\\usepackage(?:\[[^\]]*\])?\{[^}]*\}/g, '')
    .replace(/\\title\{([^}]*)\}/g, '# $1')
    .replace(/\\author\{[^}]*\}|\\date\{[^}]*\}/g, '')
    .replace(/\\begin\{document\}|\\end\{document\}/g, '')
    .replace(/\\maketitle/g, '')
    .replace(/\\section\*?\{([^}]*)\}/g, '\n\n## $1\n\n')
    .replace(/\\subsection\*?\{([^}]*)\}/g, '\n\n### $1\n\n')
    .replace(/\\subsubsection\*?\{([^}]*)\}/g, '\n\n#### $1\n\n')
    .replace(/\\textbf\{([^}]*)\}/g, '**$1**')
    .replace(/\\emph\{([^}]*)\}/g, '*$1*')
    .replace(/\\texttt\{([^}]*)\}/g, '`$1`')
    .replace(/\\begin\{(?:itemize|enumerate|description|center)\}|\\end\{(?:itemize|enumerate|description|center)\}/g, '')
    .replace(/\\item(?:\[[^\]]*\])?\s*/g, '- ')
    .replace(/\\newline|\\\\/g, '\n')
    .replace(/\\label\{[^}]*\}/g, '')
    .replace(/\\ref\{([^}]*)\}/g, '[$1]')
    .replace(/\\centering/g, '')
    .replace(/%[^\n]*/g, '')
    .replace(/\n{3,}/g, '\n\n');

  value = value.replace(new RegExp(`${TOKEN_PREFIX}LATEX_CODE_(\\d+)END`, 'g'), (_, index: string) => {
    const body = codeBlocks[Number(index)] ?? '';
    return `\n\n\`\`\`\n${body}\n\`\`\`\n`;
  });
  for (const formula of protectedMath.formulas) {
    const delimiters = formula.displayMode ? ['$$', '$$'] : ['$', '$'];
    value = value.split(formula.token).join(`${delimiters[0]}${formula.value}${delimiters[1]}`);
  }
  return value.trim();
}

function renderPlain(source: string) {
  return source
    .split(/\n{2,}/)
    .map((paragraph) => `<p>${escapeHtml(paragraph).replace(/\n/g, '<br>')}</p>`)
    .join('');
}

export function renderStatement(source: string, format: ProblemStatementFormat) {
  const value = source ?? '';
  if (!value.trim()) return '<p class="statement-empty">暂无题面内容。</p>';
  if (format === 'LATEX') return renderMarkdown(latexToMarkdown(value));
  if (format === 'MARKDOWN') return renderMarkdown(value);
  return DOMPurify.sanitize(renderPlain(value), MARKDOWN_SANITIZE_CONFIG);
}

export function normalizeStatementFormat(value: string | undefined | null): ProblemStatementFormat {
  return value === 'MARKDOWN' || value === 'LATEX' ? value : 'PLAIN';
}
