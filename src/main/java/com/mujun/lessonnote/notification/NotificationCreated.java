package com.mujun.lessonnote.notification;

/** 保存済み通知をメール送信処理へ伝えるイベントです。 */
public record NotificationCreated(long accountId, String message, String link) {
}
