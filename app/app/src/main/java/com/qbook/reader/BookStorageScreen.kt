package com.qbook.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private val StorageFamily.tint:Color get()=when(this){
    StorageFamily.IMAGES->Color(0xFF397867)
    StorageFamily.TEXT->Color(0xFF537CB0)
    StorageFamily.EDITS->Color(0xFFC78938)
    StorageFamily.DRAWINGS->Color(0xFF976594)
    StorageFamily.CONTENTS->Color(0xFF8A9850)
    StorageFamily.ORGANIZATION->Color(0xFFCB735D)
    StorageFamily.COVER->Color(0xFF4F97A9)
    StorageFamily.VECTORS->Color(0xFF8372B3)
    StorageFamily.INDEX->Color(0xFF738395)
    StorageFamily.READING->Color(0xFF577943)
    StorageFamily.MONITOR->Color(0xFF996A4F)
    StorageFamily.PARTS->Color(0xFFAA5866)
    StorageFamily.OTHER->Color(0xFF888980)
}
private fun exactBytes(n:Long)=String.format(Locale.US,"%,d",n)+if(n==1L)" byte" else " bytes"

@Composable
internal fun BookStorageScreen(book:Book,repo:BookRepository,back:()->Unit){
    var maintenance by remember(book.id){mutableStateOf(false)}
    BackHandler{if(!maintenance)back()}
    var refresh by remember(book.id){mutableIntStateOf(0)}
    var open by rememberSaveable(book.id){mutableStateOf<String?>(null)}
    var report by remember(book.id){mutableStateOf<StorageReport?>(null)}
    var busy by remember(book.id){mutableStateOf(true)}
    var error by remember(book.id){mutableStateOf(false)}
    val care=bookCarePanel(book,repo,{maintenance=it},{refresh++})
    LaunchedEffect(book.id,refresh){
        busy=true
        error=false
        try{
            report=withContext(Dispatchers.IO){repo.storage(book)}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){error=true}
        finally{busy=false}
    }
    Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally){
        Row(Modifier.widthIn(max=760.dp).fillMaxWidth().padding(horizontal=8.dp,vertical=6.dp),
            verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick=back,enabled=!maintenance,modifier=Modifier.semantics{contentDescription="Back to books"}){Glyph("back")}
            Text("Book storage",Modifier.weight(1f),fontSize=22.sp,fontFamily=FontFamily.Serif)
            if(busy)CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp),strokeWidth=2.dp)
            else TextButton(enabled=!maintenance,onClick={refresh++}){Text("Refresh")}
        }
        val data=report
        if(error || data==null){
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                Text(if(error)"Couldn’t measure this book. Tap Refresh to try again." else "Measuring book data…",
                    modifier=Modifier.padding(24.dp),color=Muted)
            }
        }else LazyColumn(Modifier.widthIn(max=760.dp).fillMaxWidth().weight(1f),
            contentPadding=PaddingValues(start=16.dp,end=16.dp,bottom=28.dp)){
            item{
                StorageSummary(book,repo,data)
                if(data.science)care(!busy && data.unavailable.isEmpty())
                if(data.unavailable.isNotEmpty()){
                    Text("Partial total. Couldn’t measure "+data.unavailable.joinToString()+". Tap Refresh to retry.",
                        color=MaterialTheme.colorScheme.error,fontSize=14.sp,modifier=Modifier.padding(top=10.dp))
                }
                Text("Storage by category",fontSize=18.sp,fontWeight=FontWeight.Medium,
                    modifier=Modifier.padding(start=4.dp,top=20.dp,bottom=8.dp).semantics{heading()})
            }
            items(data.groups,key={it.family.name}){group->
                val expanded=open==group.family.name
                StorageRow(group,expanded,data.unavailable.isNotEmpty()){
                    open=if(expanded)null else group.family.name
                }
                HorizontalDivider(color=Color(0xFFDCE2DA))
            }
            item{
                Text("How sizes are counted",fontWeight=FontWeight.SemiBold,fontSize=14.sp,
                    modifier=Modifier.padding(start=4.dp,top=20.dp,bottom=5.dp))
                Text(buildString{
                    if(data.science)append("Organized contents and page breaks are stored together under Page organization. A compact edition contains final pages and the illustrations used for reading. ")
                    else append("Text files can contain embedded navigation. Bundled archives and installed copies are counted separately when both exist. ")
                    append("Sizes use file bytes and the book’s saved text and binary data. Shared database overhead, app files, temporary caches and external PDFs are excluded. 1 MB = 1,000,000 bytes.")
                },fontSize=13.sp,lineHeight=19.sp,color=Muted,modifier=Modifier.padding(horizontal=4.dp))
            }
        }
    }
}

@Composable
private fun StorageSummary(book:Book,repo:BookRepository,data:StorageReport){
    Surface(color=Color(0xFFE7EEE4),shape=RoundedCornerShape(20.dp)){
        Column(Modifier.fillMaxWidth().padding(18.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                BookCover(book,repo,Modifier.size(58.dp,82.dp),compact=true)
                Column(Modifier.weight(1f).padding(start=16.dp)){
                    Text(book.title,fontFamily=FontFamily.Serif,fontSize=19.sp,lineHeight=24.sp)
                    Text(if(data.unavailable.isEmpty())"Total book data" else "Measured so far",
                        color=Forest,fontSize=13.sp,modifier=Modifier.padding(top=8.dp))
                    Text(storageSize(data.bytes),fontWeight=FontWeight.SemiBold,fontSize=30.sp,lineHeight=36.sp,color=Forest)
                    Text(exactBytes(data.bytes),fontSize=12.sp,color=Muted)
                }
            }
            Canvas(Modifier.padding(vertical=16.dp).fillMaxWidth().height(12.dp)
                .clip(RoundedCornerShape(6.dp)).background(Color(0xFFD1DDCF))){
                var start=0f
                if(data.bytes>0)for(group in data.groups){
                    val width=(group.bytes.toDouble()/data.bytes*size.width).toFloat()
                    if(width>0f)drawRect(group.family.tint,Offset(start,0f),Size(width,size.height))
                    start+=width
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp)){
                for((label,value) in listOf("Original book" to data.original,"Added in Qbook" to data.added)){
                    Column(Modifier.weight(1f)){
                        Text(label,fontSize=13.sp,color=Forest)
                        Text(storageSize(value),fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageRow(group:StorageGroup,expanded:Boolean,partial:Boolean,click:()->Unit){
    val empty=group.parts.isEmpty()
    val key=group.parts.singleOrNull()
    val count=when(group.family){
        StorageFamily.IMAGES,StorageFamily.DRAWINGS,StorageFamily.VECTORS->group.parts.sumOf{it.count}
        StorageFamily.EDITS->key?.takeIf{it.name=="Compressed reading pages"}?.count
        else->null
    }
    Row(Modifier.fillMaxWidth().then(if(empty)Modifier else Modifier.clickable(
        role=Role.Button,onClickLabel=if(expanded)"Hide details" else "Show details",onClick=click)
        .semantics{stateDescription=if(expanded)"Expanded" else "Collapsed"})
        .heightIn(min=56.dp).padding(horizontal=6.dp,vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.size(11.dp).background(if(empty)Color(0xFFC5CDC3) else group.family.tint,CircleShape))
        Column(Modifier.weight(1f).padding(horizontal=12.dp)){
            Text(group.title,fontSize=16.sp,lineHeight=21.sp,color=if(empty)Muted else Ink)
            if(count!=null && count>0L){
                val unit=if(group.family==StorageFamily.EDITS)"page" else "figure"
                Text(count.toString()+" "+unit+if(count==1L)"" else "s",color=Muted,fontSize=12.sp,lineHeight=17.sp)
            }
        }
        Text(if(empty && partial)"—" else storageSize(group.bytes),fontWeight=FontWeight.Medium,
            fontSize=15.sp,color=if(empty)Muted else Ink)
        Box(Modifier.width(26.dp),contentAlignment=Alignment.CenterEnd){
            if(!empty)Text(if(expanded)"−" else "+",fontSize=20.sp,color=Forest)
        }
    }
    if(expanded && !empty){
        Column(Modifier.fillMaxWidth().padding(start=29.dp,end=6.dp,bottom=12.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            for(line in group.parts){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    Text(line.name+(if(line.count>1)" × "+line.count else ""),Modifier.weight(1f),
                        fontSize=13.sp,lineHeight=18.sp,color=Muted)
                    Text(exactBytes(line.bytes),fontSize=13.sp,lineHeight=18.sp,color=Forest)
                }
            }
        }
    }
}
