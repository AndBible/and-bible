#include <stdio.h>
__attribute__((noinline)) int inner_add(int a, int b) {
    int r = a + b;
    printf("%d\n", r);
    return r;
}
__attribute__((noinline)) int outer_twice(int a) {
    return inner_add(a, a) * 2;
}
int main(void) {
    return outer_twice(3) > 0 ? 0 : 1;
}
