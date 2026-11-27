package com.cc3301.ccplayer.playback

/**
 * 画面视图几何：画面视图的尺寸，单位像素。
 *
 * 暂停态容器尺寸变化期间画面视图保持变化前的尺寸，直到播放核心按新视口重解出帧；
 * 这时它可能大于新的容器，超出部分由容器裁掉。界面按它居中放置画面。
 */
data class PictureViewSize(val width: Int, val height: Int)
