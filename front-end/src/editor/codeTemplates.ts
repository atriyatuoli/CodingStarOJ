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

export function codeFileName(language: Language) {
  return language === 'JAVA21' ? 'Main.java' : 'main.cpp';
}

export function languageLabel(language: Language) {
  return language === 'JAVA21' ? 'Java 21' : 'C++17';
}
