# Android Gemma prefix backend

The offline CMake build verifies SHA-256 digests before using these inputs.

* [Google LiteRT 2.4.2](https://dl.google.com/dl/android/maven2/com/google/ai/edge/litert/litert/2.4.2/litert-2.4.2.aar) from Google Maven. SHA-256 `d57fc1475b85bad770c9cfd3cf6fecb75cb7d9b74029b9f1da3a7f9c314a9bd8`. The unmodified AAR carries LICENSE and THIRD_PARTY_NOTICE.txt. Android packages libLiteRt.so from the same AAR used at link time.
* [Google SentencePiece 0.2.1](https://pypi.org/project/sentencepiece/0.2.1/#files) source distribution. SHA-256 `8138cec27c2f2282f4a34d9a016e3374cd40e5c6e9cb335063db66a0a3b71fad`. The source includes the Apache 2.0 license in sentencepiece/LICENSE and component licenses in sentencepiece/third_party. Only the static processor library is linked.

The small [C declarations](../app/src/main/cpp/prefix_api.h) use the [LiteRT C API](https://github.com/google-ai-edge/LiteRT/blob/main/tflite/core/c/c_api.h) and [XNNPACK delegate](https://github.com/google-ai-edge/LiteRT/blob/main/tflite/delegates/xnnpack/xnnpack_delegate.h) ABI. Revalidate the options struct, symbols, tensor shapes and instrumented round trips on both architectures before updating the dependency. Bump the persisted layout version on any incompatible change. The app reads the tokenizer from the selected, hash-verified model. No model is included in the APK.
