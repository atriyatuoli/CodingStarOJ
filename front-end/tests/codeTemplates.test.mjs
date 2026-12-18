import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import ts from 'typescript';

const source = await readFile(new URL('../src/editor/codeTemplates.ts', import.meta.url), 'utf8');
const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext } });
const editor = await import('data:text/javascript;base64,' + Buffer.from(outputText).toString('base64'));

test('selecting C17 opens main.c in C mode with a standard input/output starter', () => {
  assert.equal(editor.codeFileName('C17'), 'main.c');
  assert.equal(editor.languageLabel('C17'), 'C17');
  assert.equal(editor.monacoLanguage('C17'), 'c');
  assert.match(editor.codeTemplates.C17, /#include <stdio\.h>/);
  assert.match(editor.codeTemplates.C17, /int main\(void\)/);
});

test('selecting Python opens a Python 3 starter in main.py', () => {
  assert.equal(editor.codeFileName('PYTHON3'), 'main.py');
  assert.equal(editor.languageLabel('PYTHON3'), 'Python 3');
  assert.equal(editor.monacoLanguage('PYTHON3'), 'python');
  assert.match(editor.codeTemplates.PYTHON3, /input\(\)/);
});
