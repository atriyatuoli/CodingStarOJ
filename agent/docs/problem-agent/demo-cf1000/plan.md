分析题意：给定 n 个半开区间 [l, r)，q 次查询时刻 t，问有多少活动满足 l ≤ t < r。

这等价于：对所有左端点 l 求“l ≤ t”的个数，减去对所有右端点 r 求“r ≤ t”的个数。因为半开区间右端点不计入，而左端点计入。于是维护两个有序数组 L 和 R，分别排序后对每次查询用 upper_bound：

- 左端点计数：`upper_bound(L.begin(), L.end(), t) - L.begin()`，即首个严格大于 t 的位置之前的元素个数，也就是 ≤ t 的个数。
- 右端点计数：`upper_bound(R.begin(), R.end(), t) - R.begin()`，即 r ≤ t 的个数。

答案 = 左端点数 − 右端点数。

注意边界：若 l = r，则区间为空，左端点和右端点在同一位置，查询任意时刻两者抵消，不计入，符合逻辑。若 t 恰好等于某右端点 r，则该 r 被计入右端点计数，正好从“正在进行”中排除，对应半开区间。若 t 等于某左端点 l，则 l 被计入，活动开始。末尾位置由 upper_bound 返回 end() 时正确得到全部计数。

复杂度：排序 O(n log n)，每次查询两次二分 O(log n)，总 O((n+q) log n)，n,q ≤ 2e5 可过。

```cpp
#include <bits/stdc++.h>
using namespace std;

int main() {
    ios::sync_with_stdio(false);
    cin.tie(nullptr);
    int n, q;
    cin >> n >> q;
    vector<long long> L(n), R(n);
    for (int i = 0; i < n; ++i) {
        cin >> L[i] >> R[i];
    }
    sort(L.begin(), L.end());
    sort(R.begin(), R.end());
    while (q--) {
        long long t;
        cin >> t;
        long long a = upper_bound(L.begin(), L.end(), t) - L.begin();
        long long b = upper_bound(R.begin(), R.end(), t) - R.begin();
        cout << a - b << '\n';
    }
    return 0;
}
```