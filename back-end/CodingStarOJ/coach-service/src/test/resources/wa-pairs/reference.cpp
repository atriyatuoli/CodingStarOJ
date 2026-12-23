#include <iostream>
#include <vector>
int main() {
    int n; std::cin >> n;
    std::vector<int> a(n);
    int pairs = 0;
    for (int i = 0; i < n; ++i) {
        std::cin >> a[i];
        for (int j = 0; j < i; ++j)
            if (a[i] + a[j] == 10) ++pairs;
    }
    std::cout << pairs << '\n';
}
