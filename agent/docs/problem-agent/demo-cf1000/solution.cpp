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
