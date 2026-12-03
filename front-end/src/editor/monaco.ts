import EditorWorker from 'monaco-editor/editor/editor.worker?worker';
import type * as Monaco from 'monaco-editor';
import type { Language } from '../types';

export type MonacoApi = typeof Monaco;

let monacoPromise: Promise<MonacoApi> | undefined;
let configured = false;

const javaKeywords = [
  'public', 'private', 'protected', 'static', 'final', 'class', 'interface', 'record',
  'extends', 'implements', 'new', 'return', 'if', 'else', 'for', 'while', 'do',
  'switch', 'case', 'break', 'continue', 'try', 'catch', 'finally', 'throw', 'throws',
  'boolean', 'byte', 'char', 'double', 'float', 'int', 'long', 'short', 'void',
  'import', 'package', 'abstract', 'enum', 'instanceof', 'this', 'super', 'default',
  'var', 'yield', 'true', 'false', 'null'
];

const cppKeywords = [
  'auto', 'bool', 'char', 'const', 'double', 'int', 'long long', 'return', 'void',
  'if', 'else', 'for', 'while', 'do', 'switch', 'case', 'break', 'continue',
  'class', 'struct', 'template', 'typename', 'using', 'namespace', 'public', 'private',
  'short', 'long', 'float', 'unsigned', 'signed', 'constexpr', 'static', 'inline',
  'typedef', 'enum', 'default', 'protected', 'virtual', 'override', 'nullptr', 'true', 'false'
];

type CompletionKind = 'snippet' | 'class' | 'function' | 'keyword' | 'method' | 'field';

interface CompletionTemplate {
  label: string;
  insertText: string;
  detail: string;
  documentation?: string;
  kind: CompletionKind;
  sortGroup?: string;
}

const javaSnippets: CompletionTemplate[] = [
  {
    label: 'main',
    insertText: 'public static void main(String[] args) {\n    ${1:// write your solution}\n}',
    detail: 'Java main 方法',
    documentation: '插入在线判题要求的 main 方法。',
    kind: 'snippet'
  },
  {
    label: 'fastio',
    insertText: [
      'static final class FastScanner {',
      '    private final InputStream in = System.in;',
      '    private final byte[] buffer = new byte[1 << 16];',
      '    private int pointer = 0, length = 0;',
      '',
      '    private int read() throws IOException {',
      '        if (pointer >= length) {',
      '            length = in.read(buffer);',
      '            pointer = 0;',
      '            if (length <= 0) return -1;',
      '        }',
      '        return buffer[pointer++];',
      '    }',
      '',
      '    long nextLong() throws IOException {',
      '        int c;',
      '        do c = read(); while (c <= 32 && c != -1);',
      '        int sign = 1;',
      "        if (c == '-') { sign = -1; c = read(); }",
      '        long value = 0;',
      "        while (c > 32 && c != -1) { value = value * 10 + c - '0'; c = read(); }",
      '        return value * sign;',
      '    }',
      '',
      '    int nextInt() throws IOException {',
      '        return (int) nextLong();',
      '    }',
      '}'
    ].join('\n'),
    detail: 'OJ 快速输入类',
    documentation: '适合大量整数输入的字节缓冲读取器。',
    kind: 'snippet'
  },
  {
    label: 'buffered-main',
    insertText: [
      'public static void main(String[] args) throws Exception {',
      '    BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));',
      '    StringTokenizer tokenizer = new StringTokenizer(reader.readLine());',
      '    ${1:int n = Integer.parseInt(tokenizer.nextToken());}',
      '    StringBuilder answer = new StringBuilder();',
      '    ${2:// solve}',
      '    System.out.print(answer);',
      '}'
    ].join('\n'),
    detail: 'BufferedReader 主程序模板',
    kind: 'snippet'
  },
  {
    label: 'fori',
    insertText: 'for (int ${1:i} = ${2:0}; ${1:i} < ${3:n}; ${1:i}++) {\n    ${4}\n}',
    detail: '递增 for 循环',
    kind: 'snippet'
  },
  {
    label: 'fore',
    insertText: 'for (${1:int value} : ${2:values}) {\n    ${3}\n}',
    detail: '增强 for 循环',
    kind: 'snippet'
  },
  {
    label: 'bfs',
    insertText: [
      'ArrayDeque<${1:Integer}> queue = new ArrayDeque<>();',
      'queue.offer(${2:start});',
      'while (!queue.isEmpty()) {',
      '    ${1:Integer} current = queue.poll();',
      '    ${3:// visit neighbours}',
      '}'
    ].join('\n'),
    detail: 'BFS 队列模板',
    kind: 'snippet'
  },
  {
    label: 'gcd',
    insertText: 'static long gcd(long a, long b) {\n    while (b != 0) {\n        long next = a % b;\n        a = b;\n        b = next;\n    }\n    return Math.abs(a);\n}',
    detail: '最大公约数',
    kind: 'snippet'
  },
  {
    label: 'dsu',
    insertText: [
      'static final class DSU {',
      '    private final int[] parent;',
      '    private final int[] size;',
      '',
      '    DSU(int n) {',
      '        parent = new int[n];',
      '        size = new int[n];',
      '        for (int i = 0; i < n; i++) { parent[i] = i; size[i] = 1; }',
      '    }',
      '',
      '    int find(int x) {',
      '        while (x != parent[x]) {',
      '            parent[x] = parent[parent[x]];',
      '            x = parent[x];',
      '        }',
      '        return x;',
      '    }',
      '',
      '    boolean union(int a, int b) {',
      '        a = find(a); b = find(b);',
      '        if (a == b) return false;',
      '        if (size[a] < size[b]) { int temp = a; a = b; b = temp; }',
      '        parent[b] = a;',
      '        size[a] += size[b];',
      '        return true;',
      '    }',
      '}'
    ].join('\n'),
    detail: '并查集模板',
    kind: 'snippet'
  }
];

const cppSnippets: CompletionTemplate[] = [
  {
    label: 'main',
    insertText: 'int main() {\n    ios::sync_with_stdio(false);\n    cin.tie(nullptr);\n\n    ${1:// write your solution}\n    return 0;\n}',
    detail: 'C++17 main 模板',
    kind: 'snippet'
  },
  {
    label: 'ios',
    insertText: 'ios::sync_with_stdio(false);\ncin.tie(nullptr);',
    detail: '关闭同步并解绑 cin/cout',
    kind: 'snippet'
  },
  {
    label: 'fori',
    insertText: 'for (int ${1:i} = ${2:0}; ${1:i} < ${3:n}; ++${1:i}) {\n    ${4}\n}',
    detail: '递增 for 循环',
    kind: 'snippet'
  },
  {
    label: 'fore',
    insertText: 'for (const auto& ${1:value} : ${2:values}) {\n    ${3}\n}',
    detail: '范围 for 循环',
    kind: 'snippet'
  },
  {
    label: 'bfs',
    insertText: [
      'queue<${1:int}> q;',
      'q.push(${2:start});',
      'while (!q.empty()) {',
      '    ${1:int} current = q.front();',
      '    q.pop();',
      '    ${3:// visit neighbours}',
      '}'
    ].join('\n'),
    detail: 'BFS 队列模板',
    kind: 'snippet'
  },
  {
    label: 'dijkstra',
    insertText: [
      'using State = pair<long long, int>;',
      'const long long INF = numeric_limits<long long>::max() / 4;',
      'vector<long long> dist(${1:n}, INF);',
      'priority_queue<State, vector<State>, greater<State>> pq;',
      'dist[${2:start}] = 0;',
      'pq.push({0, ${2:start}});',
      'while (!pq.empty()) {',
      '    auto [distance, node] = pq.top();',
      '    pq.pop();',
      '    if (distance != dist[node]) continue;',
      '    for (auto [next, weight] : ${3:graph[node]}) {',
      '        if (dist[next] > distance + weight) {',
      '            dist[next] = distance + weight;',
      '            pq.push({dist[next], next});',
      '        }',
      '    }',
      '}'
    ].join('\n'),
    detail: 'Dijkstra 最短路模板',
    kind: 'snippet'
  },
  {
    label: 'gcd',
    insertText: 'long long gcd(long long a, long long b) {\n    while (b != 0) {\n        long long next = a % b;\n        a = b;\n        b = next;\n    }\n    return std::abs(a);\n}',
    detail: '最大公约数',
    kind: 'snippet'
  },
  {
    label: 'dsu',
    insertText: [
      'struct DSU {',
      '    vector<int> parent, size;',
      '',
      '    explicit DSU(int n) : parent(n), size(n, 1) {',
      '        iota(parent.begin(), parent.end(), 0);',
      '    }',
      '',
      '    int find(int x) {',
      '        while (x != parent[x]) {',
      '            parent[x] = parent[parent[x]];',
      '            x = parent[x];',
      '        }',
      '        return x;',
      '    }',
      '',
      '    bool unite(int a, int b) {',
      '        a = find(a); b = find(b);',
      '        if (a == b) return false;',
      '        if (size[a] < size[b]) swap(a, b);',
      '        parent[b] = a;',
      '        size[a] += size[b];',
      '        return true;',
      '    }',
      '};'
    ].join('\n'),
    detail: '并查集模板',
    kind: 'snippet'
  }
];

const javaSymbols: CompletionTemplate[] = [
  ['Scanner', 'Scanner ${1:scanner} = new Scanner(System.in);', '标准输入扫描器', 'class'],
  ['TreeMap', 'TreeMap<${1:Integer}, ${2:Integer}> ${3:map} = new TreeMap<>();', '有序映射', 'class'],
  ['TreeSet', 'TreeSet<${1:Integer}> ${2:set} = new TreeSet<>();', '有序集合', 'class'],
  ['System.out.println', 'System.out.println(${1:value});', '输出并换行', 'function'],
  ['ArrayList', 'ArrayList<${1:Integer}> ${2:list} = new ArrayList<>();', 'ArrayList 动态数组', 'class'],
  ['ArrayDeque', 'ArrayDeque<${1:Integer}> ${2:deque} = new ArrayDeque<>();', '双端队列', 'class'],
  ['HashMap', 'HashMap<${1:Integer}, ${2:Integer}> ${3:map} = new HashMap<>();', '哈希映射', 'class'],
  ['HashSet', 'HashSet<${1:Integer}> ${2:set} = new HashSet<>();', '哈希集合', 'class'],
  ['PriorityQueue', 'PriorityQueue<${1:Integer}> ${2:queue} = new PriorityQueue<>();', '优先队列', 'class'],
  ['StringBuilder', 'StringBuilder ${1:builder} = new StringBuilder();', '可变字符串', 'class'],
  ['Arrays.sort', 'Arrays.sort(${1:array});', '数组排序', 'function'],
  ['Arrays.fill', 'Arrays.fill(${1:array}, ${2:value});', '填充数组', 'function'],
  ['Collections.sort', 'Collections.sort(${1:list});', '集合排序', 'function'],
  ['Integer.parseInt', 'Integer.parseInt(${1:value})', '解析 int', 'function'],
  ['Long.parseLong', 'Long.parseLong(${1:value})', '解析 long', 'function']
].map(([label, insertText, detail, kind]) => ({ label, insertText, detail, kind: kind as CompletionKind }));

const cppSymbols: CompletionTemplate[] = [
  ['map', 'map<${1:int}, ${2:int}> ${3:counts};', '有序映射', 'class'],
  ['set', 'set<${1:int}> ${2:values};', '有序集合', 'class'],
  ['deque', 'deque<${1:int}> ${2:values};', '双端队列', 'class'],
  ['queue', 'queue<${1:int}> ${2:values};', '队列', 'class'],
  ['stack', 'stack<${1:int}> ${2:values};', '栈', 'class'],
  ['reverse', 'reverse(${1:values}.begin(), ${1:values}.end());', '反转区间', 'function'],
  ['binary_search', 'binary_search(${1:values}.begin(), ${1:values}.end(), ${2:target})', '二分查找', 'function'],
  ['vector', 'vector<${1:int}> ${2:values}(${3:n});', '动态数组', 'class'],
  ['string', 'string ${1:text};', '字符串', 'class'],
  ['unordered_map', 'unordered_map<${1:int}, ${2:int}> ${3:counts};', '哈希映射', 'class'],
  ['unordered_set', 'unordered_set<${1:int}> ${2:seen};', '哈希集合', 'class'],
  ['priority_queue', 'priority_queue<${1:int}> ${2:pq};', '大根堆', 'class'],
  ['min_priority_queue', 'priority_queue<${1:int}, vector<${1:int}>, greater<${1:int}>> ${2:pq};', '小根堆', 'class'],
  ['sort', 'sort(${1:values}.begin(), ${1:values}.end());', '升序排序', 'function'],
  ['lower_bound', 'lower_bound(${1:values}.begin(), ${1:values}.end(), ${2:target})', '第一个不小于目标的位置', 'function'],
  ['upper_bound', 'upper_bound(${1:values}.begin(), ${1:values}.end(), ${2:target})', '第一个大于目标的位置', 'function'],
  ['accumulate', 'accumulate(${1:values}.begin(), ${1:values}.end(), ${2:0LL})', '区间求和', 'function'],
  ['iota', 'iota(${1:values}.begin(), ${1:values}.end(), ${2:0});', '连续赋值', 'function']
].map(([label, insertText, detail, kind]) => ({ label, insertText, detail, kind: kind as CompletionKind }));

const javaOutputMembers: CompletionTemplate[] = [
  ['println', 'println(${1:value});', '输出并换行'],
  ['print', 'print(${1:value});', '输出'],
  ['printf', 'printf("${1:%d}", ${2:value});', '格式化输出']
].map(([label, insertText, detail]) => ({ label, insertText, detail, kind: 'method' as const }));

const javaArrayMembers: CompletionTemplate[] = [
  ['sort', 'sort(${1:array});', '数组排序'],
  ['fill', 'fill(${1:array}, ${2:value});', '填充数组'],
  ['binarySearch', 'binarySearch(${1:array}, ${2:target})', '二分查找'],
  ['copyOf', 'copyOf(${1:array}, ${2:newLength})', '复制数组']
].map(([label, insertText, detail]) => ({ label, insertText, detail, kind: 'method' as const }));

const javaCollectionMembers: CompletionTemplate[] = [
  ['readLine', 'readLine()', '读取一行'],
  ['nextToken', 'nextToken()', '读取下一个分词'],
  ['nextInt', 'nextInt()', '读取整数'],
  ['charAt', 'charAt(${1:index})', '读取字符'],
  ['getOrDefault', 'getOrDefault(${1:key}, ${2:defaultValue})', '读取键值或默认值'],
  ['size', 'size()', '元素数量'],
  ['isEmpty', 'isEmpty()', '是否为空'],
  ['add', 'add(${1:value})', '添加元素'],
  ['get', 'get(${1:index})', '按下标读取'],
  ['set', 'set(${1:index}, ${2:value})', '按下标修改'],
  ['put', 'put(${1:key}, ${2:value})', '写入键值对'],
  ['contains', 'contains(${1:value})', '是否包含元素'],
  ['containsKey', 'containsKey(${1:key})', '是否包含键'],
  ['offer', 'offer(${1:value})', '加入队列'],
  ['poll', 'poll()', '弹出队首'],
  ['append', 'append(${1:value})', '追加内容']
].map(([label, insertText, detail]) => ({ label, insertText, detail, kind: 'method' as const }));

const cppContainerMembers: CompletionTemplate[] = [
  ['reserve', 'reserve(${1:capacity});', '预留容量'],
  ['resize', 'resize(${1:size});', '调整大小'],
  ['find', 'find(${1:key})', '查找元素'],
  ['top', 'top()', '查看栈顶或堆顶'],
  ['push', 'push(${1:value});', '插入元素'],
  ['pop', 'pop();', '弹出元素'],
  ['push_back', 'push_back(${1:value});', '尾部添加元素'],
  ['emplace_back', 'emplace_back(${1:value});', '原地构造尾部元素'],
  ['pop_back', 'pop_back();', '删除尾部元素'],
  ['size', 'size()', '元素数量'],
  ['empty', 'empty()', '是否为空'],
  ['front', 'front()', '首元素'],
  ['back', 'back()', '尾元素'],
  ['begin', 'begin()', '首迭代器'],
  ['end', 'end()', '尾后迭代器'],
  ['insert', 'insert(${1:value});', '插入元素'],
  ['erase', 'erase(${1:iterator});', '删除元素'],
  ['clear', 'clear();', '清空容器']
].map(([label, insertText, detail]) => ({ label, insertText, detail, kind: 'method' as const }));

function completionKind(monaco: MonacoApi, kind: CompletionKind) {
  switch (kind) {
    case 'snippet': return monaco.languages.CompletionItemKind.Snippet;
    case 'class': return monaco.languages.CompletionItemKind.Class;
    case 'function': return monaco.languages.CompletionItemKind.Function;
    case 'keyword': return monaco.languages.CompletionItemKind.Keyword;
    case 'method': return monaco.languages.CompletionItemKind.Method;
    case 'field': return monaco.languages.CompletionItemKind.Field;
  }
}

function asCompletionItems(
  monaco: MonacoApi,
  templates: CompletionTemplate[],
  range: Monaco.IRange
): Monaco.languages.CompletionItem[] {
  return templates.map((item, index) => ({
    label: item.label,
    kind: completionKind(monaco, item.kind),
    insertText: item.insertText,
    insertTextRules: monaco.languages.CompletionItemInsertTextRule.InsertAsSnippet,
    detail: item.detail,
    documentation: item.documentation,
    range,
    sortText: `${item.sortGroup ?? (item.kind === 'snippet' ? '0' : '1')}-${String(index).padStart(3, '0')}-${item.label}`
  }));
}

function keywordTemplates(keywords: string[]): CompletionTemplate[] {
  return keywords.map((keyword) => ({
    label: keyword,
    insertText: keyword,
    detail: '语言关键字',
    kind: 'keyword',
    sortGroup: '3'
  }));
}

function completionRange(model: Monaco.editor.ITextModel, position: Monaco.Position): Monaco.IRange {
  const word = model.getWordUntilPosition(position);
  return {
    startLineNumber: position.lineNumber,
    endLineNumber: position.lineNumber,
    startColumn: word.startColumn,
    endColumn: word.endColumn
  };
}

function registerJavaCompletion(monaco: MonacoApi) {
  const defaults = [...javaSnippets, ...javaSymbols, ...keywordTemplates(javaKeywords)];
  monaco.languages.registerCompletionItemProvider('java', {
    triggerCharacters: ['.'],
    provideCompletionItems(model, position) {
      const range = completionRange(model, position);
      const before = model.getLineContent(position.lineNumber).slice(0, range.startColumn - 1);
      let templates = defaults;
      if (/\bSystem\.out\.$/.test(before)) templates = javaOutputMembers;
      else if (/\bArrays\.$/.test(before)) templates = javaArrayMembers;
      else if (/\.$/.test(before)) templates = javaCollectionMembers;
      return { suggestions: asCompletionItems(monaco, templates, range) };
    }
  });
}

function registerCppCompletion(monaco: MonacoApi) {
  const defaults = [...cppSnippets, ...cppSymbols, ...keywordTemplates(cppKeywords)];
  monaco.languages.registerCompletionItemProvider('cpp', {
    triggerCharacters: ['.', ':', '>'],
    provideCompletionItems(model, position) {
      const range = completionRange(model, position);
      const before = model.getLineContent(position.lineNumber).slice(0, range.startColumn - 1);
      const memberAccess = /(?:\.|->)$/.test(before);
      const templates = memberAccess
        ? cppContainerMembers
        : defaults;
      return { suggestions: asCompletionItems(monaco, templates, range) };
    }
  });
}

function configureMonaco(monaco: MonacoApi) {
  if (configured) return;
  configured = true;

  monaco.editor.defineTheme('codingstar-dark', {
    base: 'vs-dark',
    inherit: true,
    rules: [
      { token: 'comment', foreground: '6B7D99', fontStyle: 'italic' },
      { token: 'keyword', foreground: '7AA2F7' },
      { token: 'number', foreground: 'FF9E64' },
      { token: 'string', foreground: '9ECE6A' },
      { token: 'type.identifier', foreground: '7DCFFF' },
      { token: 'identifier', foreground: 'D7E1F2' }
    ],
    colors: {
      'editor.background': '#0B1220',
      'editor.foreground': '#D7E1F2',
      'editorLineNumber.foreground': '#4B5C75',
      'editorLineNumber.activeForeground': '#B7C6DD',
      'editorCursor.foreground': '#5EA1FF',
      'editor.selectionBackground': '#244C7A99',
      'editor.inactiveSelectionBackground': '#243B5A80',
      'editor.lineHighlightBackground': '#111C2E',
      'editorIndentGuide.background1': '#1E2A3D',
      'editorIndentGuide.activeBackground1': '#38516F',
      'editorBracketHighlight.foreground1': '#7AA2F7',
      'editorBracketHighlight.foreground2': '#BB9AF7',
      'editorBracketHighlight.foreground3': '#9ECE6A',
      'editorWidget.background': '#101A2B',
      'editorWidget.border': '#2A3A52',
      'editorSuggestWidget.background': '#101A2B',
      'editorSuggestWidget.border': '#2A3A52',
      'editorSuggestWidget.selectedBackground': '#1C3658',
      'editorHoverWidget.background': '#101A2B',
      'editorHoverWidget.border': '#2A3A52',
      'editorGutter.background': '#0B1220',
      'scrollbarSlider.background': '#52657F55',
      'scrollbarSlider.hoverBackground': '#6B82A366',
      'scrollbarSlider.activeBackground': '#7E96B877'
    }
  });

  monaco.editor.defineTheme('codingstar-light', {
    base: 'vs',
    inherit: true,
    rules: [
      { token: 'comment', foreground: '708096', fontStyle: 'italic' },
      { token: 'keyword', foreground: '245FD1' },
      { token: 'number', foreground: 'B54708' },
      { token: 'string', foreground: '247A3D' },
      { token: 'type.identifier', foreground: '006D8F' }
    ],
    colors: {
      'editor.background': '#F8FAFD',
      'editor.foreground': '#172033',
      'editorLineNumber.foreground': '#98A2B3',
      'editorLineNumber.activeForeground': '#475467',
      'editorCursor.foreground': '#2563EB',
      'editor.selectionBackground': '#BFDBFE99',
      'editor.lineHighlightBackground': '#EEF4FF',
      'editorIndentGuide.background1': '#E4E7EC',
      'editorIndentGuide.activeBackground1': '#B2C7E8',
      'editorWidget.background': '#FFFFFF',
      'editorWidget.border': '#D0D5DD',
      'editorSuggestWidget.background': '#FFFFFF',
      'editorSuggestWidget.border': '#D0D5DD',
      'editorSuggestWidget.selectedBackground': '#EAF2FF'
    }
  });

  registerJavaCompletion(monaco);
  registerCppCompletion(monaco);
}

export function monacoLanguage(language: Language) {
  return language === 'JAVA21' ? 'java' : 'cpp';
}

export function loadMonaco(): Promise<MonacoApi> {
  if (!monacoPromise) {
    const scope = globalThis as typeof globalThis & {
      MonacoEnvironment?: { getWorker: (_moduleId: string, _label: string) => Worker };
    };
    scope.MonacoEnvironment = {
      getWorker: () => new EditorWorker()
    };
    monacoPromise = import('./monacoRuntime').then((monaco) => {
      configureMonaco(monaco);
      return monaco;
    });
  }
  return monacoPromise;
}
