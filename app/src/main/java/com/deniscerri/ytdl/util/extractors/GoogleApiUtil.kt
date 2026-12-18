package com.deniscerri.ytdl.util.extractors

import java.net.URLEncoder

object GoogleApiUtil {
    fun getSearchSuggestions(query: String): ArrayList<String> {
        val encoded = runCatching { URLEncoder.encode(query, "UTF-8") }.getOrDefault(query)
        val url = "https://suggestqueries.google.com/complete/search?client=youtube&ds=yt&client=firefox&q=$encoded"
        val res = NetworkUtil.genericArrayRequest(url)
        if (res.length() == 0) return ArrayList()
        val suggestionList = ArrayList<String>()
        try {
            for (i in 0 until res.getJSONArray(1).length()) {
                val item = res.getJSONArray(1).getString(i)
                suggestionList.add(item)
            }
        } catch (ignored: Exception) {
            ignored.printStackTrace()
        }
        return suggestionList
    }
}