package com.qbook.reader

import androidx.compose.runtime.Composable
import android.content.Context
import android.content.Intent

internal suspend fun openChatDraft(context:Context,intent:Intent) = context.startActivity(intent)

internal const val BOX_CHAT_ENABLED=false
@Suppress("UNUSED_PARAMETER")
@Composable internal fun bookCarePanel(book:Book,repo:BookRepository,working:(Boolean)->Unit,
    refresh:()->Unit): @Composable (Boolean)->Unit = {}
@Composable internal fun studyChatBusy()=false
@Composable internal fun singleRedrawRunning()=false
@Suppress("UNUSED_PARAMETER")
internal suspend fun sendBoxToChat(view:android.view.View,prompt:String):Unit=error("Box chat requires Qbook Preview.")

@Composable internal fun DisplayTestButton(labelled: Boolean = false) = Unit

@Suppress("UNUSED_PARAMETER")
@Composable internal fun LibraryFolderButton(repo:BookRepository) = Unit

internal const val REFINEMENT_ENABLED=false
@Composable internal fun LibraryRefinementButton(repo:BookRepository) = Unit
@Composable internal fun RefinementDialog(repo:BookRepository,book:Book?,storage:(()->Unit)?,close:()->Unit) = Unit

@Suppress("UNUSED_PARAMETER")
@Composable internal fun WholeBookAction(doc:Document,repo:BookRepository,pageId:String,started:()->Unit) = Unit

@Suppress("UNUSED_PARAMETER")
@Composable internal fun SingleFigureAction(doc:Document,path:String,present:suspend (String?)->Boolean)=Unit

@Suppress("UNUSED_PARAMETER")
@Composable internal fun BackgroundRepairButton(doc:Document,page:ReadingPage,images:List<java.io.File>,
    enabled:Boolean,returnToReader:()->Unit) = Unit

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun TabletReplies(enabled:Boolean, doc:Document, page:ReadingPage, repo:BookRepository,returnToReader:()->Unit,
    previewReply:(String, Map<String,String>, String)->Unit, bookUpdated:()->Unit) = Unit

@Composable internal fun TabletHost(state:RepairState,repo:BookRepository,style:ReadingStyle,content:@Composable ()->Unit)=content()
