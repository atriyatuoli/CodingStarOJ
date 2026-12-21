import { readFile } from 'node:fs/promises';
import { createRenderer } from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';
import ts from 'typescript';

const compile = (source) => ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 }
}).outputText;
const moduleUrl = (code) => 'data:text/javascript;base64,' + Buffer.from(code).toString('base64');
const client = await readFile(new URL('../src/api/client.ts', import.meta.url), 'utf8');

export const loadPanel = async filename => {
  const source = await readFile(new URL('../src/components/' + filename, import.meta.url), 'utf8');
  const { descriptor } = parse(source, { filename });
  const component = compileScript(descriptor, { id: filename, inlineTemplate: true }).content;
  const compiled = compile(component)
    .replaceAll(/(['"])vue\1/g, JSON.stringify(import.meta.resolve('vue')))
    .replace("'../../api/client'", JSON.stringify(moduleUrl(compile(client))));
  return (await import(moduleUrl(compiled))).default;
};

/** Render Vue's public component tree in memory to inspect labels and click buttons. */
export const node = (type, text = '') => ({ type, text, props: {}, children: [], parent: null });
export const renderer = createRenderer({
  createElement: type => ({ ...node(type), getRootNode: () => ({}),
    addEventListener(name, listener) { this.props[name] = listener; } }),
  createText: text => node('text', text), createComment: () => node('comment'),
  setText: (item, text) => { item.text = text; },
  setElementText: (item, text) => { item.text = text; item.children = []; },
  parentNode: item => item.parent,
  nextSibling: item => item.parent?.children[item.parent.children.indexOf(item) + 1] ?? null,
  insert: (child, parent, anchor) => {
    parent.children.splice(anchor ? parent.children.indexOf(anchor) : parent.children.length, 0, child);
    child.parent = parent;
  },
  remove: child => { child.parent.children.splice(child.parent.children.indexOf(child), 1); },
  patchProp: (item, key, previous, value) => { item.props[key] = value; }
});
export const contents = item => [item, ...item.children.flatMap(contents)];
