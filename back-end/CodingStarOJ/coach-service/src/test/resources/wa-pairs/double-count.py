n = int(input())
a = list(map(int, input().split()))
pairs = 0
for i in range(n):
    for j in range(n):
        if i != j and a[i] + a[j] == 10:
            pairs += 1
print(pairs)
