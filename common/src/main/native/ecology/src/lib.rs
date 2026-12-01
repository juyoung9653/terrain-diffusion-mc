use std::slice;
#[no_mangle]
pub unsafe extern "C" fn ecology_pack(src: *const u8, n: i32, dst: *mut u8, cap: i32) -> i32 {
    if n <= 0 || cap <= 0 || src.is_null() || dst.is_null() { return -1; }
    let input = slice::from_raw_parts(src, n as usize);
    let output = slice::from_raw_parts_mut(dst, cap as usize);
    lz4_flex::block::compress_into(input, output).map_or(-1, |len| len as i32)
}
#[no_mangle]
pub unsafe extern "C" fn ecology_unpack(src: *const u8, n: i32, dst: *mut u8, cap: i32) -> i32 {
    if n <= 0 || cap <= 0 || src.is_null() || dst.is_null() { return -1; }
    let input = slice::from_raw_parts(src, n as usize);
    let output = slice::from_raw_parts_mut(dst, cap as usize);
    lz4_flex::block::decompress_into(input, output).map_or(-1, |len| len as i32)
}