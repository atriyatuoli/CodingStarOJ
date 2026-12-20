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
