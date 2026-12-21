"""Compile and run only the fixed, original demonstration programs below."""
import subprocess
import sys
import tempfile
from pathlib import Path

CASES = [
    ("2\n1 1", "1"), ("4\n1 2 2 1", "3"), ("6\n1 2 1 1 2 1", "1"),
    ("6\n1 3 2 1 2 1", "2"), ("5\n2 2 1 3 1", "2"),
    ("3\n1000000000 1000000000 1000000000", "1"),
]
PYTHON = """n = int(input())
a = list(map(int, input().split()))
m = min(a)
p = [i for i in range(n) if a[i] == m]
"""
PY_SOLUTIONS = [
    "print(p[-1] - p[0])",
    "print(min(j-i for i in p for j in p if i < j))",
    "print(min(y-x for x,y in zip(p,p[1:])))",
]
BODY = """
int m=a[0], best=n, first=-1, last=-1;
for(int i=0;i<n;i++) if (a[i]<m) m=a[i];
for(int i=0;i<n;i++) if(a[i]==m){
    if(first<0) first=i;
    SOLUTION
    last=i;
}
"""
SOLUTIONS = [
    "best=i-first;",
    "for(int j=i+1;j<n;j++) if(a[j]==m && j-i<best) best=j-i;",
    "if(last>=0 && i-last<best) best=i-last;",
]
C = """#include <stdio.h>
int a[200000];
int main(void){
    int n;
    scanf("%d",&n);
    for(int i=0;i<n;i++) scanf("%d",&a[i]);
""" + BODY + 'printf("%d\\n",best); return 0; }'
JAVA = """import java.util.Scanner;
public class Main {
  public static void main(String[] args) {
    Scanner in = new Scanner(System.in);
    int n=in.nextInt();
    int[] a=new int[n];
    for(int i=0;i<n;i++) a[i]=in.nextInt();
""" + BODY + 'System.out.println(best); }}'


def verify(folder, mode, extension, source, compile_cmd, run_cmd):
    (folder / ('Main.' + extension)).write_text(source)
    if compile_cmd:
        subprocess.run(compile_cmd, cwd=folder, check=True, timeout=30)
    errors = []
    for stdin, expected in CASES:
        actual = subprocess.run(run_cmd, cwd=folder, input=stdin+'\n', capture_output=True,
                                check=True, timeout=10, text=True).stdout.strip()
        if actual != expected:
            errors.append((stdin, expected, actual))
    print(extension, mode, 'differences:', errors)
    assert errors == ([(CASES[i][0], CASES[i][1], val) for i, val in [(2,'5'), (3,'5'), (5,'2')]]
                      if mode == 0 else [])


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        for i, code in enumerate(SOLUTIONS):
            for ext, compiler, standard in [('c','gcc','c17'), ('cpp','g++','c++17')]:
                verify(root, i, ext, C.replace('SOLUTION', code),
                       [compiler,'-std='+standard,'Main.'+ext,'-o','demo.exe'], [root / 'demo.exe'])
            verify(root, i, 'java', JAVA.replace('SOLUTION',code),
                   ['javac','--release','21','Main.java'], ['java','-cp','.','Main'])
            verify(root, i, 'py', PYTHON + PY_SOLUTIONS[i], [], [sys.executable,'Main.py'])
