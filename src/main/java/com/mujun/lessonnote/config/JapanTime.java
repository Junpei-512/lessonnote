package com.mujun.lessonnote.config;

import java.time.LocalDateTime;
import java.time.ZoneId;

public final class JapanTime {
	private static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");

	/** インスタンス化せず、静的な日本時間取得メソッドだけを提供します。 */
	private JapanTime() {
	}

	/** 日本標準時の現在日時をタイムゾーン情報なしの日時値として返します。 */
	public static LocalDateTime now() {
		return LocalDateTime.now(ZONE);
	}
}
