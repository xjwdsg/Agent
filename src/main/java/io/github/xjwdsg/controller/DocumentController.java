package io.github.xjwdsg.controller;

import io.github.xjwdsg.Enum.SplitEnum;
import io.github.xjwdsg.bean.Result;
import io.github.xjwdsg.dto.Document;
import io.github.xjwdsg.interceptor.AuthInterceptor;
import io.github.xjwdsg.service.DocumentService;
import io.github.xjwdsg.utils.FileUtil;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;

@Slf4j
@RestController
public class DocumentController {
    @Autowired
    @Lazy
    private DocumentController documentController;
    @Autowired
    private DocumentService documentService;
    /** 上传文件存储目录（P2-10：配置化，不再硬编码 D:/upload；默认相对路径可移植） */
    @Value("${app.upload-dir:./upload}")
    private String uploadDir;

    /**
     * 从 AuthInterceptor 注入的 request attribute 获取当前登录用户 id。
     * 禁止使用客户端传入的 userId（防 IDOR 越权）。
     */
    private Integer currentUserId(HttpServletRequest request) {
        return (Integer) request.getAttribute(AuthInterceptor.ATTR_CURRENT_USER_ID);
    }

    @PostMapping("/upload")
    public CompletableFuture<Result> upload(@RequestParam("file") MultipartFile file,
                                            @RequestParam("splitType") Integer splitType,
                                            HttpServletRequest request) {
        long start = System.currentTimeMillis();
        Integer userId = currentUserId(request);
        if(!FileUtil.judgeRealType(file.getOriginalFilename())){
            return CompletableFuture.completedFuture(Result.error("文件类型不正确"));
        }
        String fileName = generateFileName(file.getOriginalFilename());
        log.info("文档上传开始: userId={}, fileName={}, size={}, splitType={}",
                userId, fileName, file.getSize(), splitType);
        Path path = Paths.get(uploadDir);
        if(Files.notExists(path)){
            try {
                Files.createDirectories(path);   // createDirectories：支持多级目录
            } catch (IOException e) {
                log.error("创建上传目录失败: {}", path, e);
                throw new RuntimeException(e);
            }
        }
        Path finalPath = path.resolve(fileName);
        try {
            Files.copy(file.getInputStream(),finalPath, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            log.error("保存上传文件失败: path={}, fileName={}", path, fileName, e);
            throw new RuntimeException(e);
        }
        Long aLong = documentService.selectMaxDocumentIdByUserId(userId);
        int i = documentService.saveDocument(userId, aLong + 1, fileName);
        log.info("文档上传完成: userId={}, documentId={}, 耗时={}ms",
                userId, aLong + 1, System.currentTimeMillis() - start);
        // 线程池拒绝兜底：清理已写入的 DB 行 + 磁盘文件，避免孤儿数据
        try {
            CompletableFuture<Result> future = Async(userId, finalPath.toString(), aLong + 1, splitType);
            return future;
        } catch (RejectedExecutionException e) {
            log.error("上传切分任务被线程池拒绝, userId={}, documentId={}", userId, aLong + 1, e);
            documentService.cleanupUpload(userId, aLong + 1, finalPath.toString());
            return CompletableFuture.completedFuture(Result.error("系统繁忙，请稍后重试"));
        }
    }
    private String generateFileName(String fileName) {
        String safeFileName = System.currentTimeMillis()+"_"+fileName;
        return safeFileName;
    }
    public CompletableFuture<Result> Async(Integer userId, String filePath, Long documentId, Integer splitType) {
        if(splitType.equals(SplitEnum.SPLIT_BY_SENTENCE.getSplitId())){
            return documentService.splitBySentence(userId,filePath,documentId);
        }else if (splitType.equals(SplitEnum.SPLIT_BY_PARAGRAPH.getSplitId())){
            return documentService.splitByParagraph(userId,filePath,documentId);
        }else if(splitType.equals(SplitEnum.SPLIT_BY_RECURSIVE.getSplitId())){
            return documentService.splitByRecursive(userId,filePath,documentId);
        }else{
            return documentService.splitByLlm(userId,filePath,documentId);
        }
    }
    @GetMapping("/document")
    public Result getDocument(HttpServletRequest request){
        Integer userId = currentUserId(request);
        List<Document> list = documentService.selectDocumentByUserId(userId);
        return Result.ok("获取成功",list);
    }
    @GetMapping("/chunks")
    public Result getChunks(@RequestParam("documentId")Integer documentId, HttpServletRequest request){
        Integer userId = currentUserId(request);
        return Result.ok("获取成功",documentService.getChunks(userId,documentId));
    }
    @DeleteMapping("/document/delete")
    public CompletableFuture<Result> deleteDocument(@RequestParam("documentId")Long documentId, HttpServletRequest request){
        Integer userId = currentUserId(request);
        return documentService.deleteDocument(userId,documentId);
    }
}
