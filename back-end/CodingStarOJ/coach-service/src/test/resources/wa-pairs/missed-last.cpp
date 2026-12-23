#include <iostream>
#include <vector>
int main() {
    int n; std::cin >> n;
    std::vector<int> a(n);
    for (auto& x : a) std::cin >> x;
    int pairs = 0;
    for (int i = 0; i < n; ++i)
        for (int j = i + 1; j < n - 1; ++j)
            if (a[i] + a[j] == 10) ++pairs;
    std::cout << pairs << '\n';
}
