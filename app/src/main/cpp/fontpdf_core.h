// C ABI of the Rust core (rust/fontpdf-core). All returned strings are
// heap-allocated JSON and must be released with fontpdf_free_string().
#pragma once

#ifdef __cplusplus
extern "C" {
#endif

char* fontpdf_extract(const char* pdf_path);
char* fontpdf_apply(const char* in_path, const char* out_path, const char* edits_json);
char* fontpdf_make_sample(const char* out_path);
char* fontpdf_version();
void fontpdf_free_string(char* ptr);

#ifdef __cplusplus
}
#endif
