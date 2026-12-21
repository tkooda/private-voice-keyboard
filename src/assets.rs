//! Access to the app's `filesDir`.

use jni::objects::JObject;
use jni::JNIEnv;
use std::path::PathBuf;

/// Resolves the app's `filesDir` via the given Context.
pub fn files_dir(env: &mut JNIEnv, context: &JObject) -> anyhow::Result<PathBuf> {
    let files_dir_obj = env
        .call_method(context, "getFilesDir", "()Ljava/io/File;", &[])?
        .l()?;
    let path_str_obj = env
        .call_method(
            &files_dir_obj,
            "getAbsolutePath",
            "()Ljava/lang/String;",
            &[],
        )?
        .l()?;
    let path_string: String = env.get_string(&path_str_obj.into())?.into();
    Ok(PathBuf::from(path_string))
}
