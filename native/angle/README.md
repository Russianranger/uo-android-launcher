# ANGLE for experimental Mali support

`scripts/fetch-angle.py` downloads Termux's `angle-android` package (ANGLE
`f09a19cebdaf04bddcd3101e9783207cb5cf3e13`, Vulkan backend, arm64) for the
experimental Mali graphics option. VirGL's Android server loads these libraries
with `--angle-dir`, so it draws through the phone's Vulkan driver instead of its
OpenGL ES driver.

`termux-keyring/` holds the apt signing keys from
[termux/termux-packages](https://github.com/termux/termux-packages/tree/1e6ed3cb18671944a9fc546e1f0febb84a0a848f/packages/termux-keyring)
at commit `1e6ed3cb18671944a9fc546e1f0febb84a0a848f` (the pacman key is omitted).
The repository's signed `InRelease` must verify against one of them before any
index or package is used. SHA-256 of the vendored keys:

```
46502e5633a4ce767a9ffb7234e9c4d96bba8b9a749a3dc93e31f2eb2af71fc3  2096779623.gpg
b3544fdc776b138da0fa9a2441dc6b55b959a7e7b2be965ea7375c9d8d205cee  agnostic-apollo.gpg
483a44793434b076c2793e8c539de279cad891f4586aa8b67d5fd4587a21947b  grimler.gpg
070762bc8630c00aa1f365bdc158024a5721099b7aef5070df9c9aec35686fe6  kcubeterm.gpg
4e6473b5916ffd6a2b7082c0e81431cc2590a6e912be2bf5de6c734022e586b8  landfillbaby.gpg
fba4cee6ecdc03f5ae2de08534bc23fedcfc05beb055a804c39ea10466b15141  mradityaalok.gpg
21c385d5a30107453bd60582d64e2f6e5f5ce11e340ac05e57f943f9c0235420  termux-autobuilds.gpg
663e3deeef983616b17768efc0e1d39b4dacb2d37f241ab104ca1c0ceb7ad1f2  thunder-coding.gpg
```

ANGLE is BSD-3-Clause; parts of it and its dependencies are Apache-2.0 and other
permissive licenses. See `docs/TRASC-THIRD-PARTY-NOTICES.md`.
