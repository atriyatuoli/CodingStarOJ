## 数学定义

给定长度为 \(n\) 的非降序列 \(a_1\le a_2\le\cdots\le a_n\)，以及 \(q\) 个相互独立的查询 \(x\)。对每个查询，求：

\[
f(x)=\#\{i\mid a_i\le x\}-\#\{i\mid a_i<x\}
\]

即序列中等于 \(x\) 的元素个数。

等价地，令：

\[
L(x)=\min\{i\mid a_i\ge x\},\qquad R(x)=\min\{i\mid a_i>x\}
\]

其中下标从 \(1\) 开始，若集合为空则取 \(n+1\)。则：

\[
f(x)=R(x)-L(x)
\]

## 输入协议

第一行包含两个整数 \(n,q\)。

第二行包含 \(n\) 个整数 \(a_i\)，保证非降。

接下来 \(q\) 行，每行一个整数 \(x\)。

输出 \(q\) 行，每行一个整数，表示对应查询的答案。

## 复杂度

每次查询进行两次二分查找：时间 \(O(\log n)\)，总时间 \(O((n+q)\log n)\)，空间 \(O(n)\)。

```cpp
#include <bits/stdc++.h>
using namespace std;

int main() {
    ios::sync_with_stdio(false);
    cin.tie(nullptr);

    int n, q;
    cin >> n >> q;

    vector<int> a(n);
    for (int i = 0; i < n; ++i) cin >> a[i];

    while (q--) {
        int x;
        cin >> x;

        int l = int(lower_bound(a.begin(), a.end(), x) - a.begin());
        int r = int(upper_bound(a.begin(), a.end(), x) - a.begin());

        cout << r - l << '\n';
    }

    return 0;
}
```