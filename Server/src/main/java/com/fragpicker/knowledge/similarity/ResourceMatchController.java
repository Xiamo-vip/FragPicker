package com.fragpicker.knowledge.similarity;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.ingestion.ShareLinkResolver;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/similarities")
public class ResourceMatchController {
    public record Preview(String shareText) {
        @Override public String toString() { return "Preview[redacted]"; }
    }
    public record Page(List<ResourceMatchMapper.Match> items, boolean hasMore) {}

    private final ShareLinkResolver links;
    private final ResourceMatchMapper matches;

    public ResourceMatchController(ShareLinkResolver links, ResourceMatchMapper matches) {
        this.links = links;
        this.matches = matches;
    }

    @PostMapping("/preview")
    public ResponseEntity<Page> preview(@AuthenticationPrincipal CurrentUser user, @RequestBody Preview input) {
        var source = links.resolve(input.shareText());
        var key = PlatformKey.from(source);
        return page(matches.find(user.id(), 0, source.toASCIIString(), key.map(PlatformKey::platform).orElse(null),
                key.map(PlatformKey::resourceKey).orElse(null), null));
    }

    @GetMapping("/{id}/resources")
    @Transactional(readOnly = true)
    public ResponseEntity<Page> resources(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
        var source = matches.source(user.id(), id);
        if (source == null) throw new ApiException(HttpStatus.NOT_FOUND, "FRAGMENT_NOT_FOUND", "未找到投喂记录");
        return page(matches.find(user.id(), id, null, source.platform(), source.resourceKey(), source.sha256()));
    }

    private ResponseEntity<Page> page(List<ResourceMatchMapper.Match> rows) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Page(rows.stream().limit(20).toList(), rows.size() > 20));
    }
}
