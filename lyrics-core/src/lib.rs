pub mod search;
pub mod timing;
#[cfg(any(target_os = "android", feature = "jvm-test"))]
mod android;
#[cfg(any(target_os = "android", test, feature = "jvm-test"))]
mod android_domain;
#[cfg(windows)]
mod platform_windows;
#[cfg(any(windows, test, feature = "desktop-test"))]
mod desktop;

#[allow(dead_code)] // Some helpers are standalone review/test entry points.
#[path = "windows_auto_search.rs"]
mod auto_metadata;
