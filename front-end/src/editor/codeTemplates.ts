import type { Language } from '../types';

export const codeTemplates: Record<Language, string> = {
  JAVA21: `import java.io.*;
import java.util.*;

public class Main {
    public static void main(String[] args) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        StringTokenizer tokenizer = new StringTokenizer(reader.readLine());

        long a = Long.parseLong(tokenizer.nextToken());
        long b = Long.parseLong(tokenizer.nextToken());
        System.out.println(a + b);
    }
}
`,
  PYTHON3: `a, b = map(int, input().split())
print(a + b)
`,
  C17: `#include <stdio.h>

int main(void) {
    long long a, b;
    if (scanf("%lld %lld", &a, &b) == 2) {
        printf("%lld\\n", a + b);
    }
    return 0;
}
`,
  CPP17: `#include <bits/stdc++.h>
using namespace std;

int main() {
    ios::sync_with_stdio(false);
    cin.tie(nullptr);

    long long a, b;
    cin >> a >> b;
    cout << a + b << '\\n';
    return 0;
}
`
};

const editorLanguages = {
  JAVA21: { fileName: 'Main.java', label: 'Java 21', mode: 'java' },
  CPP17: { fileName: 'main.cpp', label: 'C++17', mode: 'cpp' },
  PYTHON3: { fileName: 'main.py', label: 'Python 3', mode: 'python' },
  C17: { fileName: 'main.c', label: 'C17', mode: 'c' }
} satisfies Record<Language, { fileName: string; label: string; mode: string }>;

export const codeFileName = (language: Language) => editorLanguages[language].fileName;
export const languageLabel = (language: Language) => editorLanguages[language].label;
export const monacoLanguage = (language: Language) => editorLanguages[language].mode;
