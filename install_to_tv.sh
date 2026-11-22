#!/bin/bash
APK="/Users/sama/Desktop/projects/ai-service/android-voice/app/build/outputs/apk/debug/app-debug.apk"
IP="192.168.31.2:5555"

echo "Waiting for Jio STB at $IP to wake up..."
while true; do
    if ping -c 1 -W 1 192.168.31.2 >/dev/null 2>&1; then
        echo "Device is responding to ping! Connecting ADB..."
        adb connect "$IP"
        sleep 1
        DEVICE=$(adb devices | grep -E "192.168.31.2:5555|device$" | awk '{print $1}')
        if [ -n "$DEVICE" ]; then
            echo "Device connected: $DEVICE"
            echo "Installing Option A build..."
            adb -s "$DEVICE" install -r "$APK"
            echo "Ensuring Accessibility Service is active..."
            adb -s "$DEVICE" shell settings put secure enabled_accessibility_services "com.nik.voiceassistant/com.nik.voiceassistant.service.PhoneAgentService"
            adb -s "$DEVICE" shell settings put secure accessibility_enabled 1
            echo "Option A installed and activated successfully!"
            exit 0
        fi
    fi
    sleep 3
done
