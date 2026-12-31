package me.rerere.rikkahub.data.datastore
data class DisplaySetting(val updateCheckDisabledUntilEpochMillis:Long=0)
data class Settings(val init:Boolean=false,val displaySetting:DisplaySetting=DisplaySetting())
