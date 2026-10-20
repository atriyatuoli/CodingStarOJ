declare module 'monaco-editor/editor/editor.api' {
  export * from 'monaco-editor';
}

declare module 'monaco-editor/editor/editor.worker?worker' {
  const EditorWorker: { new(): Worker };
  export default EditorWorker;
}

declare module 'monaco-editor/languages/*';
declare module 'monaco-editor/editor/contrib/*';
declare module 'monaco-editor/features/*';
