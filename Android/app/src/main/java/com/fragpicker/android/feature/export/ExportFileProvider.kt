package com.fragpicker.android.feature.export

import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.FileInputStream
import java.io.FileNotFoundException

/** Grant-only, read-only, bounded export directory. No generic cache/files/root path is exposed. */
class ExportFileProvider:FileProvider(){
    private fun file(uri:Uri)=try{ExportStore.resolve(requireNotNull(context),uri)}catch(_:Exception){throw FileNotFoundException("Export cache unavailable")}
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor {
        if(mode!="r")throw FileNotFoundException("Export is read only")
        val (e,f)=file(uri);try{require(FileInputStream(f).use{exportDigest(it,e.meta)}==e.meta.sha);file(uri)}catch(_:Exception){throw FileNotFoundException("Export cache integrity check failed")}
        return super.openFile(uri,"r") ?: throw FileNotFoundException("Export cache unavailable")
    }
    override fun getType(uri:Uri):String?=file(uri).first.meta.mime
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor {
        val (e,_)=file(uri);val columns=projection?.toList()?:listOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(columns.toTypedArray(),1).apply{addRow(columns.map{when(it){OpenableColumns.DISPLAY_NAME->e.meta.filename;OpenableColumns.SIZE->e.meta.size;else->null}})}
    }
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException("Export is read only")
}
