package com.fragpicker.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.feature.review.*
import com.fragpicker.android.core.auth.AuthApiFailure
import org.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReviewCardsTest{
    @get:Rule val ui=createComposeRule()
    private fun card()=JSONObject("""{"id":7,"fragmentId":4,"segmentId":5,"revision":1,"startMs":0,"endMs":1000,"question":"原问题","answer":"原答案","kind":"QUESTION_ANSWER","origin":"USER"}""")
    @Test fun editCarriesVersionAndReceivesNewQuestion(){
        var row=card();var body:JSONObject?=null
        ui.setContent{MaterialTheme{ReviewCardsScreen({m,_,b->if(m=="GET")JSONObject().put("items",JSONArray(listOf(row))).put("nextBefore",JSONObject.NULL) else{body=b;row=card().put("revision",2).put("question",b!!.getString("question"));JSONObject().put("card",row)}},{},{})}}
        ui.onNodeWithTag("card_edit_7").performScrollTo().performClick();ui.onNodeWithTag("card_edit_question").performTextReplacement("新问题")
        ui.onNodeWithTag("card_edit_save").performClick();ui.onNodeWithTag("card_question_7").assertTextEquals("新问题");assertEquals(1L,body!!.getLong("revision"))
    }
    @Test fun deletionRequiresConfirmationAndPreservesRevisionInPath(){
        var deleted=false;var path=""
        ui.setContent{MaterialTheme{ReviewCardsScreen({m,p,_->if(m=="DELETE"){deleted=true;path=p;JSONObject()}else JSONObject().put("items",if(deleted)JSONArray()else JSONArray(listOf(card()))).put("nextBefore",JSONObject.NULL)},{},{})}}
        ui.onNodeWithTag("card_delete_7").performScrollTo().performClick();assertFalse(deleted)
        ui.onNodeWithTag("card_delete_confirm").performClick();ui.onNodeWithTag("cards_empty").assertExists();assertEquals("/api/v1/reviews/cards/7?revision=1",path)
    }
    @Test fun conflictDoesNotOverwriteWithRefreshedRevisionOrAutoRetry(){
        var writes=0
        ui.setContent{MaterialTheme{ReviewCardsScreen({m,_,_->if(m=="GET")JSONObject().put("items",JSONArray(listOf(card()))).put("nextBefore",JSONObject.NULL)else{writes++;throw AuthApiFailure(409,"REVIEW_CARD_CHANGED")}},{},{})}}
        ui.onNodeWithTag("card_edit_7").performScrollTo().performClick();ui.onNodeWithTag("card_edit_save").performClick();ui.waitForIdle();assertEquals(1,writes)
        ui.onAllNodesWithText("卡片版本已变化或上次操作可能已成功，请关闭对话框并刷新核对，不会自动覆盖。").assertCountEquals(2)
    }
}
