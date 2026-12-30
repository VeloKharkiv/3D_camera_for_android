use jni::objects::{JByteArray, JObject};
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_com_example_camera_MainActivity_processFrame(
    env: JNIEnv,
    _this: JObject,
    input: JByteArray,
) {
    let data = match env.convert_byte_array(input) {
        Ok(bytes) => bytes,
        Err(error) => {
            eprintln!("Failed to read byte array: {error:?}");
            return;
        }
    };

    let _frame_size = data.len();
}
